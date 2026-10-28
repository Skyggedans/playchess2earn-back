# playchess2earn-back

The PlayChess2Earn server: Kotlin 2.3.21 / Spring Boot 3.5.13 / Spring Modulith
1.4.11 on JDK 21, Gradle 9.5 through the wrapper, Postgres + Redis + Artemis +
LiveKit around it. One Boot application, 41 Modulith modules under
`src/main/kotlin/com/playchess2earn/chess/`.

The Flutter client lives in a **separate repository**,
[`playchess2earn-front`](https://github.com/playchess2earn-com/playchess2earn-front)
(its working directory is usually called `playchess2earn`, and its default
branch is `master`, not `main`). `playchess2earn-web` is a dead 2024
experiment — ignore it.

Trunk-based: commit straight to `main`, no feature branches.

## Getting started

```bash
git clone git@github.com:playchess2earn-com/playchess2earn-back.git
cd playchess2earn-back
bash scripts/setup.sh
```

`scripts/setup.sh` initialises the `scalachess-wrapper` submodule, publishes its
Scala artifacts into your `~/.m2` with `sbt publishM2`, copies `.env.example`
to `.env` and installs the pre-commit hook. **Nothing resolves before that
publishM2** — `scalachess-wrapper_3`, `scalachess_3` and `scalalib-core_3` are
in no remote repository, so a plain `./gradlew build` on a fresh clone fails
with what looks like a network error and is not one.

You need: JDK 21, sbt, Docker (Testcontainers), and dev values for the five
settings that have no default — `POSTGRES_USER`, `POSTGRES_PASSWORD`,
`JWT_SECRET_KEY` and the two
`SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_*` values. Ask the
repository owner; they are not in git and never will be.

## Running it

```bash
docker network create pc2e_edge          # once; both compose projects attach to it
docker compose up -d --scale pc2e=1      # first boot on an empty ./data must be one replica
./gradlew bootRun                        # or run the app outside compose
```

`docker compose up` with an empty `./data` bootstraps the schema through
`beforeMigrate__bootstrap_hibernate_owned_tables.sql` under an advisory lock —
see [docs/database-bootstrap.md](docs/database-bootstrap.md). Note that
`bootRun` re-applies `.env` over your shell environment, so an inline
`SPRING_DATASOURCE_URL=…` is ignored.

## Tests

```bash
./gradlew gameRulesTest   # seconds — the game-rules contract alone
./gradlew test            # the real gate, ~15 min; needs Docker
```

One heavy Gradle run per machine at a time: exit 143 in the middle of a suite is
the OOM killer, not a test failure.

## Where the rules are

- **[CLAUDE.md](CLAUDE.md)** — how to work in this repo: the traps that have
  each already cost a day, migration numbering, locking order, Modulith rules,
  the commit and Jira conventions. Read it before your first change. Both
  developers' AI agents read it automatically at session start.
- **[.claude/skills/kotlin-style/SKILL.md](.claude/skills/kotlin-style/SKILL.md)**
  — the formatting and structure contract. The Gradle build declares no
  formatter, so this file and [.editorconfig](.editorconfig) are all there is.
- **[docs/](docs/)** — the game-rules contract, e2e, deploys, backfills,
  money enforcement, the database bootstrap, the GCP stand.

## The pre-commit hook

`.githooks/pre-commit` runs `tools/check_module_boundaries.sh` and nothing else:
plain bash, no network, no JVM, about a tenth of a second. It catches a module
reaching into another's internals, an import cycle, cross-module field
injection, and a `@Transactional` next to an `@ApplicationModuleListener` — the
last of which stops the application from starting at all.

It is a stopgap for mistakes that otherwise cost a full Kotlin compile to find.
The real gate is `./gradlew test`. Never `git commit --no-verify`.
