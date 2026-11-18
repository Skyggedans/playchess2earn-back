# Database bootstrap: how an empty database becomes the production schema

## The problem this solves

Ten tables were never created by any Flyway migration: `users`, `user_roles`,
`lobby`, `games`, `moves`, `chat_messages`, `notifications`, `tokens`,
`complaints` and `game_recording`. Production got them from Hibernate's
`ddl-auto: update`, which Spring Boot runs **after** Flyway. Every migration
that touches them is guarded with `to_regclass()` and silently skips when the
table is not there, and V12 — the first unguarded `REFERENCES users(id)` — dies
on an empty database with `relation "users" does not exist`. Until 2026-09-16
nothing could boot against an empty `./data`; a database could only be created
by restoring a dump of another one.

## How it works now

`src/main/resources/db/migration/beforeMigrate__bootstrap_hibernate_owned_tables.sql`
is a Flyway **callback**, not a migration: Flyway runs it before V1 on every
`migrate()`, never records it in `flyway_schema_history` and never checksums
it. Its single `DO` block:

1. takes `pg_advisory_xact_lock(hashtext('pc2e-schema-bootstrap'))` — the two
   production replicas boot together;
2. returns if `users` exists (production, dev, the replica that lost the race);
3. returns if `flyway_schema_history` holds any applied version other than a
   `0` baseline (a test slice baselined at V(n) over a hand-made table);
4. otherwise creates the ten tables in the shape the entities describe today,
   Hibernate's constraint names included, and the 71 `<table>_seq` sequences
   Hibernate would create for the `GenerationType.AUTO` entities.

V1..V117 then run as on any other database: every `ADD COLUMN IF NOT EXISTS`
is a no-op, the guarded blocks execute instead of skipping, V2 creates
`game_rounds` (its `CREATE TABLE` sits inside the `games` guard), V8 adds
`games_status_check` — the one CHECK the bootstrap deliberately omits, because
V8 adds it without `DROP IF EXISTS` — and V51 rewrites it, V45 seeds 220
puzzles and V67 advances `puzzles_seq` past them. Hibernate's `ddl-auto: update`
then finds nothing structural to do.

A fresh database therefore has the **production** shape, not the dev
workstation's: dev was itself bootstrapped Hibernate-first long ago, so its
`game_rounds` carries Hibernate's names (`fkd5qtpkdkfyj5297narljw01tw`, …) and
two CHECKs V2 never creates, while a fresh database — like production — has
V2's `fk_moves_round`, `fk_game_recording_round`, `uq_game_recording_round` and
`game_rounds_game_id_fkey`.

## Why production is untouched

- Nothing under `V*` was edited; `AppliedMigrationChecksumsTest` pins every
  applied checksum, so an edit fails the build before Flyway's
  `validate-on-migrate` can refuse to boot.
- The callback returns at its first `IF` on any database that has `users`.
  Verified on a restored copy of a V116 database: `Successfully validated 117
  migrations`, the callback executed and changed nothing, only V117 applied.
- V117 (`tournaments.starting_notified_at`, `idx_sponsors_status`) is
  `IF NOT EXISTS` for two objects Hibernate had already added everywhere.

## What the tests prove

| Test | Proves |
| --- | --- |
| `MigrateFromEmptyDatabaseRawTest` | V1..V156 (the latest) run on an empty Postgres 18; history rank 1 is V1 with no baseline row; V56 recorded as JDBC; every index/constraint any migration declares exists (`MigrationDeclaredObjects` parses the files); a second `migrate()` changes nothing; a replica that finds the tables already there still reaches the latest version; nothing resolves below V1. |
| `FreshDatabaseMigrationTest` | The Spring Boot slice boots Flyway then Hibernate with `ddl-auto=validate`; the update script Hibernate would run contains only the `uk<hash>` unique keys it re-creates on every boot and the column-type rewrites pinned in `hibernate-type-drift.txt`, and every pinned rewrite still happens (a fixed column leaves the list); every column an entity declares `text` is text; 72 sequences with increment 50; the puzzle seed and its sequence; the CHECK lists the chain owns. |
| `AppliedMigrationChecksumsTest` | Every migration on the classpath is pinned and unchanged. |

Run them alone with
`./gradlew test --tests 'com.playchess2earn.chess.migration.*'`.

## Rules for future migrations

- **Never edit an applied migration.** A change is a new version.
- **Do not edit the bootstrap callback.** It is frozen at V116; a fresh
  database must reach the current schema through the same V117+ path an
  existing one does.
- A new entity with `GenerationType.AUTO` needs
  `CREATE SEQUENCE IF NOT EXISTS <table>_seq START WITH 1 INCREMENT BY 50;`
  in its migration — Hibernate would create it, but then the fresh path and
  the upgrade path differ.
- `DROP CONSTRAINT IF EXISTS` before any `ADD CONSTRAINT` on the ten tables
  (the V8 lesson).
- Declare column types the way the entity does. Hibernate 6.6's
  `ddl-auto: update` ALTERs a column to the entity's type at boot, so a
  migration that says `VARCHAR(45)` for a column the entity leaves at the
  default gets `varchar(255)` on every database anyway — and a migration that
  says `TEXT` gets `varchar(255)` too, which is a narrowing. The 38 columns
  where this still happens are listed in
  `src/test/resources/db/hibernate-type-drift.txt` (EG-500's V127 took the
  six narrowings that data could reach off it); a new one fails
  `FreshDatabaseMigrationTest`, and the fix is to align one side, not to
  extend the list.
- A column the entity declares `columnDefinition = "text"` needs its migration
  to make it text. Hibernate compares such a column by type alone, and to the
  driver varchar and text are one type: it never widens a varchar(255) to it,
  and its update script says nothing. `FreshDatabaseMigrationTest` checks each
  one on the migrated schema. A `length = N` column has no such blind spot —
  Hibernate compares the length and ALTERs it at boot.

## Operating notes

- First boot on an empty `./data`: expect
  `Executing SQL callback: beforeMigrate - bootstrap hibernate owned tables`,
  a burst of `WARN … column "…" already exists, skipping` lines (Postgres
  notices from `ADD COLUMN IF NOT EXISTS`, harmless), then
  `Successfully applied 149 migrations`. Start **one** replica first
  (`--scale pc2e=1`); the second replica's callback blocks on the advisory lock
  and returns.
- Verification, as of V132 (measured 2026-10-09 on an empty Postgres 18 by
  booting the jar; V131 and V132 add a table each, earlier versions since V124
  none; V133 widens a CHECK and V134 adds two columns, neither a table; V135
  adds a table; V136 widens a CHECK; V137 dates rows and adds an index; V138 adds a unique key; V139 adds a column and widens two CHECKs; V140 adds columns, a partial unique index and widens a CHECK; V141 adds a column; V142 adds two columns; V143 widens a CHECK; V144 widens a CHECK; V145 adds a column; V146 adds a table; V147 widens a CHECK; V148 adds a column; V149 adds a table. The history count grows with every
  migration, the table count with every new table):
  `SELECT count(*), max(installed_rank) FROM flyway_schema_history`
  → `132 | 132` (`133 | 133` from V133, `134 | 134` from V134, `135 | 135` from V135, `136 | 136` from V136, `137 | 137` from V137, `138 | 138` from V138, `139 | 139` from V139, `140 | 140` from V140, `141 | 141` from V141, `142 | 142` from V142, `143 | 143` from V143, `144 | 144` from V144, `145 | 145` from V145, `146 | 146` from V146, `147 | 147` from V147, `148 | 148` from V148, `149 | 149` from V149); `SELECT count(*) FROM pg_tables WHERE schemaname = 'public'`
  → 93 (94 from V135, 95 from V146, 96 from V149); `SELECT count(*) FROM puzzles` → 220.
- A database that was created Hibernate-first with Flyway off (the pre-fix
  workaround) still cannot run the chain from 0: V8 fails on the duplicate
  `games_status_check`. Adopt such a database by verifying its shape by hand
  and baselining at 116 (`flyway baseline -baselineVersion=116`, or
  `SPRING_FLYWAY_BASELINE_VERSION=116` for one boot); it will then be missing
  the ~80 indexes and constraints only migrations declare, which
  `MigrationDeclaredObjects.names()` lists.
