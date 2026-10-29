# playchess2earn-back

Kotlin 2.3.21 / Spring Boot 3.5.13 / Spring Modulith 1.4.11 on JDK 21, Gradle 9.5 wrapper. One Boot application, 41 Modulith modules under `src/main/kotlin/com/playchess2earn/chess/` (`game`, `lobby`, `money`, `sponsor`, `tournament`, `crypto`, …) plus `shared` — declared `Type.OPEN` in `src/main/java/.../shared/package-info.java` — which holds the persistence base, web/STOMP, security, shared events and utils. Reach into `shared.*` freely; into another feature module only through a port or its `@NamedInterface("dto")` package. `src/test/kotlin` mirrors the module tree and the repo-wide guards sit at its root. Trunk-based: commit straight to `main`, no feature branches. The Flutter client is a separate repo on branch `master`.

## Setup (once per clone)

```bash
bash scripts/setup.sh
```

Initialises the `scalachess-wrapper` submodule, runs `sbt publishM2` inside it, copies `.env.example` to `.env`, sets `git config core.hooksPath .githooks`.

- **Gradle resolves nothing before that publishM2.** `com.playchess2earn:scalachess-wrapper_3:0.0.1`, `scalachess_3` and `scalalib-core_3` exist only in your `~/.m2`; without them every task dies with "Could not find com.playchess2earn:scalachess-wrapper_3", which reads like a network problem and is not one. Check `ls ~/.m2/repository/com/playchess2earn` before debugging a build.
- `.env` is gitignored and holds real secrets. A new setting goes into `.env.example` too, and only variables listed under `pc2e`'s `environment:` in `docker-compose.yml` ever reach the app.

## How to work here

- **Read `.claude/skills/kotlin-style/SKILL.md` before writing or editing any `.kt` file.** Mandatory, every session, every file. The Gradle build declares no formatter — no ktlint, spotless or detekt — so that skill plus `.editorconfig` are the entire formatting contract, and nothing else will catch you. If you have the ktlint binary, run it on the file you touched and nothing else: 642 of 1494 files are not clean, and a wider run buries your change.
- The pre-commit hook (`.githooks/pre-commit`) runs the module/feature boundary check and nothing else: plain bash, no network, no model, seconds. It works on any machine, with no GPU and no extra tooling.
- **The real gate is `./gradlew test`.** The boundary rules are JUnit + ArchUnit + Modulith tests and need a full Kotlin compile, so the hook cannot run them. Run the suite before you push, not before every commit. `./gradlew gameRulesTest` is the seconds-long game-rules subset.
- **Never `git commit --no-verify`** — it skips the whole hook, not just the part you are impatient with.
- Every task gets tests. The house pattern is a RED `test(scope): … must …` commit landing immediately before the `fix(…)`/`feat(…)` that makes it pass.
- There is no `@SpringBootTest` anywhere: every service is instantiated directly, so nothing refreshes a context and a wiring or annotation mistake stays invisible until boot. That is why the reflection/ArchUnit guards exist — when you add a rule, add its guard.
- Repository tests extend `PostgresRepositoryTest` (singleton Testcontainers Postgres, Flyway off); migration tests use a raw container with `baselineVersion(n-1).target(n)`. Never H2 — it accepts queries Postgres rejects.
- One heavy Gradle run at a time per machine: exit 143 in the middle of a suite is the OOM killer, not a test failure. `./gradlew --stop` fixes a `GradleWorkerMain` not-found error, but it stops every daemon for the user — with someone else building, kill your own by PID.

## The agent harness

- `bash scripts/setup-agent.sh` installs what an agent needs here, and `--check` reports it without installing. It is deliberately **not** part of `scripts/setup.sh`: it talks to npm, to the plugin marketplace and to the network, and a build must not.
- **Skills**: JetBrains' Kotlin set (`Kotlin/kotlin-agent-skills` — JPA entity mapping plus eight tooling ones) and `find-skills`, installed globally through the `skills` CLI; the agent id is **`claude-code`**, and a plain `claude` is refused with "Invalid agents". `.claude/skills/kotlin-style` is committed instead of installed — it is the formatting contract the build has no linter for, and the `PostToolUse` hook in `.claude/settings.json` points the agent at it by path on every `.kt` edit.
- **`rust-skills` is installed into `analysis-engine/` and nowhere else**, so it is offered on the Rust engine and never on the Kotlin side. The install is a symlink into the machine's own skills store, so `/analysis-engine/.claude/` is gitignored like the rest of `.claude`.
- **Plugins** (all from `claude-plugins-official`): `superpowers` — the process skills the house workflow is built on, and the reason an agent here brainstorms before building and writes a failing test first; `remember`; `atlassian` for Jira and Confluence; `kotlin-lsp` and `rust-analyzer-lsp` for go-to-definition over 1500 Kotlin files and the Rust engine.
- **MCP**: `.mcp.json` is committed, so a fresh clone sees `codegraph` and Claude Code asks once whether to trust it. `codegraph` is `npm i -g @colbymchenry/codegraph` and answers "what calls this" off a pre-built index instead of a grep sweep; the `.codegraph/` index is per-machine and building it is your decision (`codegraph init .`).
- `ktlint` is optional and only ever printed, not installed: the skill says to run it on the file you touched and nothing else, because 642 of 1494 files are not clean and a wider run buries your change.
- Not installed by the script and not shared: anything that authenticates per person (the Jira login, Telegram, Figma, Firebase), your model and effort settings, your permission allow-list, and `rtk`. `--extras` installs the public optional half and prints the one user-scope hook rtk needs rather than editing your settings for you.

## Migrations

- **The version number is taken at PUSH time, never when you write the file.** `out-of-order` and `validate-on-migrate` sit at their defaults (false / true), so a number reserved ahead of a lower one that lands later is a production boot failure, not a merge conflict. Reserved per-developer ranges are wrong here.
- Write `V000__name.sql` while you work; after `git pull --ff-only`, rename it to the next free number and commit. Read the head from the directory, never from a document: `ls src/main/resources/db/migration/ | sort -t V -k2 -n | tail -1`.
- **Never edit an applied migration — a typo in a comment counts.** `AppliedMigrationChecksumsTest` pins every checksum. A new migration appends one line to `src/test/resources/db/applied-migration-checksums.txt`: pin `N=0`, run the test, take the real checksum off the failure message.
- The same migration bumps `(1..N)` in `FreshDatabaseMigrationTest` and `MigrateFromEmptyDatabaseRawTest`, and the counts in `docs/database-bootstrap.md`.
- V56 is a Kotlin migration (`src/main/kotlin/db/migration/V56__Collusion_indexes.kt`), not SQL, and has no checksum line.
- **Flyway runs before `ddl-auto: update`.** A migration cannot touch a column Hibernate has not created yet: add the column in the migration itself (`ADD COLUMN IF NOT EXISTS`). An index on a Hibernate-owned table is declared on the entity **and** in a guarded `CREATE INDEX IF NOT EXISTS`. Guard every block with `to_regclass('public.x') IS NULL → RETURN`, because a fresh database has nothing to migrate.
- **A new value on a `@Enumerated(STRING)` column needs a CHECK-widening migration** — `DROP CONSTRAINT IF EXISTS <table>_<col>_check`, re-add with the full value set. `ddl-auto` never widens it, and inside a listener the rejected insert is silent: look for `event_publication` rows with a null completion date.
- `beforeMigrate__bootstrap_hibernate_owned_tables.sql` is a callback, never versioned, never checksummed, frozen at V116 — never edit it. A new `GenerationType.AUTO` entity needs `CREATE SEQUENCE IF NOT EXISTS <table>_seq INCREMENT BY 50` in its migration.
- Cover a data migration with a `migration/*MigrationTest.kt` that builds the OLD schema and asserts the data actually moved.

## Modulith rules

- A dependency A→B where B→A already exists is a cycle, and `ModularityTests` reddens the whole suite for it. Invert the edge: a port interface in the depended-upon module plus a `*Adapter` `@Component` in the module that already points at it. Known back-edge: `livekit → game`.
- No field injection of another module's bean, `shared` included. MapStruct owns a mapper's constructor, so wrap the cross-module bean in a same-module `@Component` and field-inject that (`GameFrameSettings`, `MaintenanceDowntime`).
- `@ApplicationModuleListener` already **is** `@TransactionalEventListener` + `@Async` + `@Transactional(REQUIRES_NEW)`. A second `@Transactional` on the same method stops the context from starting at all; delegate to a `@Transactional` method through a `@param:Lazy self` instead.
- Publish a module event **inside** the transaction whose work it describes — `TransactionalPublishingTest` walks callers up and fails a publish from a non-transactional root. Work that must not run in the transaction (pushes, socket closes) goes on `afterCompletion(STATUS_COMMITTED)`.

## Locking and transactions

Five tickets were lost to this. In this order, every time:

1. Answer every refusal that touches no money **before** `findByIdForUpdate`. A lock held across a refusal is a denial of service anyone signed in can run (EG-628).
2. Take the lock, then **re-check the row's own state under it** — the unlocked answer is the one from before the wait.
3. One global order, never the reverse: brand → campaign → mission → claim; `users` rows in id order; the lobby / tournament / campaign row before any money moves.
4. **Both racing writers lock, not just the one named in the ticket.** EG-625: `cancel` only `save`d a copy, so locking `leave` alone would have fixed nothing.
5. Lock through a `*RowLock` repository fragment — `em.find` → `em.lock(PESSIMISTIC_WRITE)` → `em.refresh`. A `@Lock @Query` hands back the instance already in the persistence context, unrefreshed; `em.find(…, PESSIMISTIC_WRITE)` on an entity with EAGER joins reads first and locks after (follow-on locking). Both are stale.
6. A new `*RowLock` must join `GameAggregateWriteBoundaryTest`'s `EntityManager` allow-list **and** get its own "only finds, locks and refreshes" rule — that test is the first thing to go red.
7. Any write of `users.rating` or `user_ratings` calls `ratingService.lockPlayers(...)` first (users rows, id order, `FOR NO KEY UPDATE`) and writes the headline through `updateRating` + `refreshed`.
8. An idempotency `exists…` check belongs **under** the lock. Read before it, a redelivery passes on a stale snapshot, waits, then dies on the unique key and dead-letters.

## The other traps

- A `@Modifying` repository query brings no transaction, where `saveAndFlush` did. Moving a write between them needs `@Transactional` on the query method, or non-transactional callers fail with "No EntityManager with actual transaction available".
- `@Modifying(clearAutomatically = true)` detaches everything loaded before it; a lazy proxy touched afterwards throws. Read every scalar you need first, and re-read the entity if you must write it after.
- Never `runCatching { repository.save(...) }` against a unique constraint: the commit throws after the handler returned and the caller gets 409. Use `insert … on conflict do nothing` — and such an entity needs `GenerationType.IDENTITY`, not `AUTO`.
- There is no `jackson-datatype-jsr310`. An `Instant` on a response DTO is a 500 the moment the field is non-null. Send epoch milliseconds as `Long`, and assert it through a bare `ObjectMapper`.
- MapStruct with Kotlin lies three ways: a non-null DTO field with no entity source NPEs at runtime; only the **first** value-returning `@AfterMapping` is ever called; a target data class whose parameters all have defaults maps **nothing**. Verify against the real JSON frame, not the mapper's object.
- Bean Validation is dead unless both positions are right: `@Valid @RequestBody dto: T` (parameter, not type position) and `@field:NotEmpty` (not bare, not `@param:`). Wrong placement compiles and enforces nothing.
- `open-in-view: false`: a public read method that touches a LAZY association must be `@Transactional`, or it is a `LazyInitializationException` on the first real request (`PuzzleTransactionBoundaryTest`).
- `ddl-auto: update` rewrites column types to the entity's at every boot — it narrows `TEXT` to `varchar(255)` and never widens. Fix on the entity (`columnDefinition = "text"`, `length`) **and** in a migration; the migration alone loses at the next boot.
- The Redis cache manager is `transactionAware()`, so a cache put/evict or `@CachePut` issued from an `afterCommit` callback is silently dropped. Hook on `afterCompletion(STATUS_COMMITTED)` instead.
- `compileKotlin` runs `-Xreturn-value-checker=full` as an **error** (the test source set does not, so `val _ =` will not compile there). Fix a new "Unused return value" with `@IgnorableReturnValue` on the callee only when the result is a genuine by-product, otherwise `val _ = call()` at the call site. Never annotate anything in `Game.kt`, `saveGame`, `settleRating`, or a command returning a `User`.
- After adding a method to an interface a test implements with `by`, run `./gradlew compileTestKotlin --rerun`: Kotlin incremental compilation misses delegates and you get an `AbstractMethodError` that looks like a code bug.
- ArchUnit's `should().callMethod(...)` **passes on a class that makes no calls at all**. Pin the allowed caller with `methodCallsFromSelf` and watch the check fail before you trust it.
- A new `@Scheduled` job takes no `scheduler =` unless it is milliseconds-fast and a second matters; then add it to REALTIME in `ScheduledJobPlacementTest`. Never set the scheduler through a `SchedulingConfigurer` — it replaces the router and every realtime job silently lands on the default pool.
- A `games` row is written only by `GameService.saveGame` or a targeted `@Modifying` query, and only `StompPushes` sends through a messaging template (a push is best-effort). Both are ArchUnit-pinned and both failures read as unrelated to your change.
- `./gradlew bootRun` re-applies `.env` over the inherited environment, so `SPRING_DATASOURCE_URL=… ./gradlew bootRun` still hits the `.env` database. Edit `.env`, run the jar, or pass `--args='--spring.datasource.url=…'`.
- The image build compiles with the system Gradle and needs `gradle.properties` (`kotlin.daemon.jvmargs=-Xmx3g`) copied into the builder; it can fail while `./gradlew bootJar` passes. Never pipe `docker compose build` to `tail` — the pipe masks the exit code and the old jar keeps running.

## Cross-repo rules

- `docs/game-rules.md` exists in both repos with the **same 98 `GR-<AREA>-<nn>` ids**, and **this repo owns the wording**: a new id is allocated here first. A rule is a row here + `@GameRule("GR-…")` on the back test + the row and the `GR-…: ` test-name prefix in the front, in the same change. One id, one test per repo; changing a rule's text is a product decision, not a refactor.
- A new STOMP topic or `/app` mapping needs a row in `WebSocketMessageAuthorizationTest`, and **it ships and is deployed before the front subscribes**. A refused SUBSCRIBE is an ERROR frame that closes the whole socket and puts the client into a reconnect loop. Personal topics live under `/topic/user/{id}/…`; never use `simpDestMatchers` for a STOMP rule (it matches every frame type).
- Any change where one side must go first — a field the client will read, a removed endpoint, a migration — states the **deploy order in the Jira ticket**: back-first or front-first, and which migration rides along.

## Commits and Jira

- `type(scope): <one English sentence, present tense, lowercase start, saying what is now true> (EG-NNN)`. Long subjects are the norm (~120 chars median) and bodies are essentially never used. Scopes are this repo's module names — `game`, `sponsor`, `crypto`, `money`, `tournament` (singular; the front repo writes `tournaments`). Two real ones:
  - `fix(tournament): a player withdrawing from an event that is being cancelled at that same moment gets their entry fee back exactly once — both the withdrawal and the cancellation now read the event under its row lock, so one waits for the other, and a withdrawal that finds the event already pulled is told it is over instead of refunding a fee the cancellation's settlement is refunding too (EG-625)`
  - `test(money): a brand-new player's two first writes at once must both land on one row — a welcome bonus while their first deposit is credited — and that row must be opened by the conflict-safe insert rather than by a JPA insert whose violation aborts the transaction the re-read then fails in (EG-622)`
- **Never add a `Co-Authored-By` trailer**, or any other attribution line, to a commit message.
- Jira project **EG**. Everything written there — summary, description, comments — is English; Russian stays in chat. File the ticket, assign it to the owner, render commit refs as GitHub links (`https://github.com/playchess2earn-com/playchess2earn-back/commit/<sha>`), and transition it to Done (transition id 41).

## Two developers, one trunk

- **Claim the ticket before you start** by assigning it to yourself in Jira. Two agents in one module is how duplicate fixes and colliding migrations happen.
- Never reserve a migration number for yourself — see *Migrations*.
- **Stage by explicit path**: `git add src/main/kotlin/...`. Never `git add .` or `-A`; the repository root collects heap dumps, `.env`, credential JSONs and `data/`.
- **Whoever pushes owns the red.** Run `./gradlew test` before pushing; if `main` is red, fix it or revert your own commit instead of pushing on top of it.
- Pull with `git pull --ff-only`, and re-run the suite after a pull that touched a module you are working in: a Modulith cycle or a boundary violation can arrive from the other side.
