# Boot-time repairs: the journal and the dry run

Four things write to the database when a replica starts, before it serves a
request: the **game-duration** backfill (`duration_ms` for games that ended
before the stat existed), the **rating-history** replay (once, when no history
exists: every round live play rated, in play order, in each round's own seats,
dated when it ended — EG-502), the **service-account** provisioning (from `SERVICE_ACCOUNTS`), and
the **puzzle import** (when `PUZZLE_IMPORT_ENABLED`). The **series-score**
backfill that raised undercounted matches is gone (EG-445): the score is now
recounted from the rounds whenever a round is decided, and its per-colour
check would have "repaired" every series whose colours alternate (EG-501).
Each used to run on every start with one log line and a count, no switch, and
no record of which rows it touched. A wrong candidate query would have
rewritten rows on a deploy with nothing to show for it and nothing to revert
from.

Now every repair is two halves — `plan()` reads and says what would change,
`apply()` writes exactly that — and the `backfill` module runs them all at
boot in a mode, in a transaction, and journals the result.

## Modes

| `BACKFILL_MODE` | Plans | Writes | Journals |
|---|---|---|---|
| `APPLY` (default) | yes | yes | the changes as actually written |
| `DRY_RUN` | yes | **no** | the plan, status `PLANNED` |
| `OFF` | no | no | nothing |

`BACKFILL_MODE` sets the default for all; `BACKFILL_RUNNERS_<NAME>` overrides
one — the names are single lowercase words on purpose, so they survive the
environment: `gameduration`, `ratinghistory`, `serviceaccounts`,
`puzzleimport`. An empty override is ignored. A boot that does not apply
everything says so with one WARN line — `DRY_RUN` and `OFF` also stop the
service-account provisioning and the puzzle import, so on a fresh host the
canary would find no accounts. A repair with nothing to change leaves no
journal row, only a log line. A repair that fails is journalled as `FAILED`
with its error — in its own transaction, so the row survives the rollback —
and then fails the boot, as it always did; a journal that cannot be written
is logged and never replaces the repair's own error, nor fails a boot whose
repair already committed.

The log carries the diff too: `Backfill gameduration | m1 | durationMs: null →
612000`, fifty rows and a count of the rest.

## Two replicas

A deploy starts both replicas at once, and each runs the repairs at boot. They
take turns (EG-530): the whole run, every repair from plan to journal, is held
under a Postgres advisory lock on a connection of its own, so the second
replica plans only once the first has committed, finds nothing to change, and
journals nothing. Before the lock both planned the same rows before either
wrote; with an empty rating history both would have replayed every rated round
into the ratings.

The second replica waits up to `BACKFILL_LOCK_WAIT` (5 minutes: with its
boot, under `deploy.sh`'s seven for every replica to be ready), logging once
that it is waiting. Past that it skips the repairs with a WARN and boots on; the first is
running them, or is stuck. A replica that dies holding the lock loses its
connection, and Postgres lets the lock go with it. The puzzle import is not
under the lock: it is its own runner, and its insert skips ids already in the
bank.

The service-account provisioning still writes each account in a transaction
of its own, so a race that gets past the lock (a replica with an older build)
costs the loser neither that account (the winner wrote it) nor the others in
its plan.

## The journal

`backfill_runs` (V122): one row per run — `runner`, `mode`, `status`
(`PLANNED` | `APPLIED` | `FAILED`), `started_at`, `finished_at`, `examined`
(rows looked at), `changed` (the exact count), `changes` (jsonb: up to
`BACKFILL_JOURNAL_LIMIT` = 1000 rows of `{key, before, after}`), `error`,
`build_version`.

```sql
select id, runner, mode, status, examined, changed, build_version, started_at
from backfill_runs order by started_at desc limit 20;

select jsonb_array_elements(changes) from backfill_runs where id = 42;
```

Over HTTP, ADMIN only:

- `GET /admin/backfills` — the last fifty runs, without their changes;
- `GET /admin/backfills/{id}` — one run, changes included;
- `POST /admin/backfills/{name}/dry-run` — the repair's plan against the live
  database, right now, written nowhere (not to the rows, not to the journal).
  This is the look to take before a deploy that ships a changed repair. It
  covers the four `Backfill` repairs; the puzzle import is a stream, not a
  plan, and is dry-run only at boot (`BACKFILL_RUNNERS_PUZZLEIMPORT=DRY_RUN`).
  `ratinghistory`'s plan reads every rated round — cheap only while the
  history is empty, which is the only time it plans anything.

These paths are exempt from the maintenance wall, like `/admin/maintenance`:
the look is meant to be taken behind it.

The `before` of every change is the row as it was read before anything was
written; a wrong repair is reverted from it.

## Before a risky deploy

Either boot the new build with `BACKFILL_MODE=DRY_RUN` on one replica and read
the `PLANNED` rows, or — cheaper — call `POST /admin/backfills/<name>/dry-run`
on a running replica once the new build is up behind the maintenance wall
(`scripts/deploy.sh` raises it before the canary plays). When the plan is what
you expect, the next boot in `APPLY` writes it and journals what it wrote.

The service-account plan never carries a password: it says whether the row
exists, its roles and switches, and whether the password is the configured one
(`configured` / `other` before, `kept` / `rotated` / `set` after). The puzzle
import journals counts — rows read, skipped, offered to the insert, inserted,
and the bank's size before and after — not six million rows; a dry run can
only say how many it would offer, since the insert skips ids already in the
bank.

## Adding a repair

Implement `com.playchess2earn.chess.backfill.Backfill`: a `name` (one lowercase
word), `plan()` that only reads and returns a `Plan(changes, examined)` with
each row's `before` and `after`, and `apply(plan)` that writes the plan it is
handed and returns the changes with the `after` each row actually got. Register
it as a `@Component`; the orchestrator finds it. Test the two halves apart —
what the plan says, what applying it writes — as `GameDurationBackfillTest`
does. Never put a secret in a change.
