---
description: First-run setup of this clone on a developer's own machine — JDK, sbt, the Scala artifacts, .env, Docker, the boundary gate and the house rules. Written for macOS on Apple Silicon; says where Linux differs.
---

# Set this clone up, end to end

You are bringing a **fresh clone of the playchess2earn Kotlin backend** to the state where the
developer can boot the app, run the suite, and write a commit that passes the pre-commit hook.

Assume **macOS on Apple Silicon, zsh, Homebrew** unless what you find says otherwise. Apple Silicon
is not incidental here: three images in the compose stack cannot run natively on arm64, and the
path that avoids them is the one you should take.

Work the steps in order and say in one line what happened after each. Reply to the developer in the
language they write to you in; anything you write *into the repository* stays English.

## How to behave here

- **Survey before you install.** Step 1 only reads. Show what is missing and what you propose to
  install, then do it.
- **Never invent a secret.** Three settings ship as placeholders and must be replaced with real
  values that only the owner has. Stop and ask.
- **Never print the contents of `.env`** once it is filled, and never commit it.
- **Do not commit anything** during onboarding — the developer has no ticket yet.
- When a step fails, check **Symptoms** at the bottom first. Two of those failures read exactly like
  a network outage and are not.
- `sbt publishM2` (step 3) and `./gradlew test` (step 6) are the long ones — minutes and about a
  quarter of an hour. Say so and ask before starting them.

## Step 0 — read the house rules

Read `CLAUDE.md` at the repository root, in full. Then read
`.claude/skills/kotlin-style/SKILL.md` — there is **no formatter anywhere in this repo**: not in
the hook, not in Gradle, not in CI. Kotlin shape is held by that skill and by hand, so read it
before the first `.kt` edit of every session.

Two rules in **CLAUDE.md** override your own defaults. Honour them from now on:

1. **No attribution trailer in any commit message** — no `Co-Authored-By:`, no
   `🤖 Generated with Claude Code`, no variant. Your harness may carry a standing instruction to add
   one; this repository overrides it. Twenty-two old commits carry such a trailer and nothing since
   2026-09; do not take them as precedent.
2. **Stage by explicit path.** Never `git add -A`, never `git add .`. The tree holds `.env`,
   heap dumps, machine-local state and possibly the other developer's work in progress.

## Step 1 — survey the machine (read-only)

```bash
sw_vers 2>/dev/null; uname -m
for b in git java sbt docker jq node npx; do printf '%-7s ' "$b"; command -v "$b" || echo '— MISSING'; done
java -version 2>&1 | head -1
/usr/libexec/java_home -V 2>&1 | head -5
docker info --format '{{.Architecture}} {{.OSType}} mem={{.MemTotal}} cpus={{.NCPU}}' 2>/dev/null || echo 'docker daemon NOT running'
git config --get core.hooksPath || echo 'git hooks NOT installed'
git submodule status
ls ~/.m2/repository/com/playchess2earn/scalachess-wrapper_3/0.0.1 2>/dev/null || echo 'scalachess artifacts NOT published'
```

Report it as a short table, then say what you are about to install.

## Step 2 — install what is missing, JDK first

```bash
brew install --cask temurin@21      # JDK 21 — install this BEFORE sbt
brew install sbt jq
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export PATH="$JAVA_HOME/bin:$PATH"
java -version                       # must print openjdk version "21.0.x"
```

Put those two `export` lines in `~/.zshrc`. **This repo declares no Java toolchain** — no
`settings.gradle`, no `jvmToolchain`, no foojay resolver — so `JAVA_HOME` is the only thing deciding
which compiler runs, and Gradle will never download a JDK for you. Homebrew's `sbt` formula pulls
the latest `openjdk` as its own dependency, which is why the JDK goes in first and `JAVA_HOME` is
pinned after.

`jq` is not cosmetic: the committed `.claude/settings.json` PostToolUse hook begins with
`command -v jq || exit 0`, so without it the kotlin-style reminder never fires on any `.kt` edit —
no warning, no failure, just quiet drift.

A **Docker daemon** must be running from step 5 onwards. Before the first heavy run, open Docker
Desktop → Settings → Resources and give it **at least 8 GB** (12 GB if the compose stack is also
up): the suite keeps ~30 Postgres containers alive at once. Also `docker login` — the first run
pulls a lot and Docker Hub's anonymous rate limit is shared per IP address.

## Step 3 — run the setup script

```bash
bash scripts/setup.sh
```

Idempotent, and it does: `git submodule update --init --recursive` →
`sbt publishM2` in `scalachess-wrapper/` → `cp -n .env.example .env` →
`git config core.hooksPath .githooks` → `chmod +x gradlew`.

The sbt step is the long one — it compiles lichess `scalalib` and `scalachess` from Scala 3 source
and publishes three artifacts into `~/.m2`. **Two of the three exist in no remote at all**
(`com.playchess2earn:scalachess-wrapper_3` and `org.lichess:scalalib-core_3`), so Gradle can only
get them from `mavenLocal()`. Verify before trusting anything downstream:

```bash
ls ~/.m2/repository/com/playchess2earn/scalachess-wrapper_3/0.0.1
ls ~/.m2/repository/org/lichess/scalalib-core_3/11.10.5
ls ~/.m2/repository/com/github/lichess-org/scalachess/scalachess_3/17.15.5
```

Three directories, each with a `.jar` and a `.pom`. If they are missing, every later Gradle task
dies with `Could not find com.playchess2earn:scalachess-wrapper_3:0.0.1`, listing mavenCentral and
jitpack as searched — which reads exactly like a network problem and is not one. **Never add a
repository to `build.gradle.kts` to "fix" it**: jitpack is already declared there and serves only
the third coordinate, so adding anything changes nothing.

## Step 4 — fill in `.env` and prepare Docker

`scripts/setup.sh` copied `.env.example` to `.env`. Compose declares five of its keys required
(`${VAR:?}`), but the example already assigns all five — so nothing will complain, and that is the
trap. `POSTGRES_USER` and `POSTGRES_PASSWORD` ship as `postgres`/`postgres` and match the datasource
block: leave them. **Three carry placeholders that must be replaced with real dev values, and these
are what to ask the owner for:**

- `JWT_SECRET_KEY` — ships as `replace-with-a-long-random-secret`
- `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_ID` — ships as `your-google-client-id`
- `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_SECRET` — ships as `your-google-client-secret`

Ask also for `credentials.json` (the GCP service-account / FCM key) if the stack is to run: it is
gitignored and bind-mounted into two services, and when it is absent **Docker creates an empty
directory with that name** in the repo root, which then sits in the tree looking like a real file.

```bash
docker network create pc2e_edge     # declared external, shared with the front's nginx; once per machine
docker compose config -q            # parses the files; see the caveat below
grep -E '^(JWT_SECRET_KEY|SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_(ID|SECRET))=' .env
```

`docker compose config -q` only catches a key that is **absent or empty**. It goes silent over a
file still full of placeholders, so it is a parse check, not proof. The `grep` is the real check:
anything still reading `replace-with-a-long-random-secret`, `your-google-client-id` or
`your-google-client-secret` is unfilled, and the failure will surface much later at OAuth login.

One more thing worth knowing now: **in Docker**, a variable reaches the application only if it is
listed under `pc2e`'s `environment:` in `docker-compose.yml`. There is no `env_file`, and `.env` is
in `.dockerignore`. Adding a key to `.env` alone changes nothing in the container, silently. Running
natively with `./gradlew bootRun` is the opposite: that task re-applies every line of `.env` over
the process environment, so an inline `SOMEVAR=x ./gradlew bootRun` is ignored — edit `.env`.

## Step 5 — prove the gate and the toolchain

```bash
bash tools/check_module_boundaries.sh      # the entire pre-commit hook: plain bash + awk, ~0.1 s
git config --get core.hooksPath            # must print .githooks
./gradlew gameRulesTest --console=plain    # the game-rules contract
```

Expected: `✓ module boundaries OK — N files, N modules, N cross-module edges, N listeners.`, then
`.githooks`, then a green `gameRulesTest`.

That last one cold-compiles the whole tree, so budget several minutes on a fresh clone. It needs a
working **Docker** daemon as well as the JDK and the `~/.m2` artifacts: two of the contract tests
extend `PostgresRepositoryTest` and start a `postgres:18-alpine` Testcontainer. If it fails with
`Could not find a valid Docker environment`, that is Docker, not your JDK or your `~/.m2`.

The boundary check enforces four Modulith rules: no reaching into another module's internals past
its named interfaces, no cycles in the cross-module import graph, no cross-module field injection,
and no `@Transactional` beside an `@ApplicationModuleListener` unless it is `REQUIRES_NEW` or
`NOT_SUPPORTED`.

## Step 6 — the test suite

Ask first; this is ~15 minutes. Pick one of these two, never a mixture:

```bash
docker login && ./gradlew test --console=plain          # simplest: Ryuk reaps the containers for you
```

```bash
TESTCONTAINERS_HUB_IMAGE_NAME_PREFIX=mirror.gcr.io/library/ TESTCONTAINERS_RYUK_DISABLED=true \
  ./gradlew test --console=plain                        # exactly what CI does; then: docker container prune
```

The two env vars go **together**. The mirror prefix is applied to every unqualified Docker Hub
image, Ryuk's included, and `mirror.gcr.io/library/testcontainers/ryuk` does not exist — so the
prefix on its own dies at the very first container, before a single test runs. That is why CI sets
`TESTCONTAINERS_RYUK_DISABLED: 'true'` in the same block. With Ryuk off, clean up afterwards.

The suite needs a Docker **daemon** and nothing else — every integration point is a Testcontainer
(`postgres:18-alpine`, `redis:8-alpine`), no test touches a host port, and the compose stack does
not need to be up. Under Docker Desktop, Testcontainers needs no configuration; if you run colima or
OrbStack instead you will have to point `DOCKER_HOST` and friends at your socket, and
`./gradlew gameRulesTest` is the cheap probe for whether you got it right.

Run one heavy Gradle run at a time.

## Step 7 — run the application

**Do not run a bare `docker compose up -d` on Apple Silicon.** `docker-compose.override.yml` merges
automatically and brings the list to 19 services, three of which cannot run natively on arm64:

- **`analysis-engine`** builds fine on arm64 and then dies on every start — the Fairy-Stockfish
  release it pins publishes no Linux arm64 binary. It restart-loops with `Exec format error`,
  `analysis-engine-lb` waits on its health, and `pc2e` waits on the lb, so the app never comes up
  and nothing in the output mentions chess engines.
- **`pc2e`** itself: the Dockerfile unconditionally downloads a `linux-x64` JDK tarball, so an arm64
  builder fails deep in the build at `sbt publishM2` or `gradle bootJar` with
  `cannot execute binary file: Exec format error`. It looks like an sbt problem; it is an
  architecture problem.
- **`redis-commander`** publishes no arm64 manifest at all. It is a dev convenience — leave it out
  rather than emulate it.

The **MinIO** images are a separate blocker: nobody can pull them anonymously today
(`401 UNAUTHORIZED`), which also stops `egress`, which waits on `minio-init`.

Run this instead — the two datastores in Docker, the application natively on the arm64 JDK:

```bash
docker compose up -d postgres redis      # add artemis only if STOMP_RELAY_ENABLED=true
./gradlew bootRun
```

`http://localhost:8080`, readiness at `/actuator/health/readiness`. A first boot on an empty
`./data` bootstraps the production schema shape through the `beforeMigrate` callback. Nothing to
configure for the analysis engine: under `bootRun` it is already off — `analysis.enabled` defaults
to `false`, and only the compose `pc2e` service turns it on.

`docker compose config --services` shows the full 19 before you start anything. If you genuinely
need the x86-64 images, add `platform: linux/amd64` to those three services and keep Docker Desktop
on the Apple Virtualization framework with the Rosetta box ticked — Docker VMM removes Rosetta and
breaks bind-mount auto-sharing, and this stack bind-mounts a dozen-plus host paths including the
Postgres cluster at `./data`.

## Step 8 — the agent harness (optional but recommended)

```bash
bash scripts/setup-agent.sh --check    # reports gaps, installs nothing, exits 1 while anything is missing
bash scripts/setup-agent.sh            # installs them
bash scripts/setup-agent.sh --check    # re-check: a plain run exits 0 even when items are still missing
codegraph init .                       # the per-machine index; the script never does this for you
command -v codegraph || echo 'MISSING' # the committed .mcp.json names it by bare name
```

It is deliberately not part of `scripts/setup.sh` — it talks to npm and the plugin marketplace, and
a build must not. If `codegraph` is MISSING the MCP server cannot start; its real binary may live
under `~/.codegraph/versions/*/bin` or `$(npm prefix -g)/bin`, neither of which is on a stock macOS
PATH. Fix `~/.zshrc` and open a new terminal — a spawned MCP server keeps the old environment. If
`npm i -g` fails with `EACCES`, do not `sudo`: check `npm prefix -g` and either use Homebrew's node
or `npm config set prefix ~/.npm-global`.

The script also symlinks `analysis-engine/.claude/skills/rust-skills` into the tree. That path is
gitignored — leave it alone, do not try to commit it.

## Step 9 — the other repository

This is the server half. The Flutter client is a **separate repository**, and the working directory
name matters on both sides:

```bash
cd .. && git clone git@github.com:playchess2earn-com/playchess2earn-front.git playchess2earn
```

Then open Claude Code there and run its own `/onboard`. Note the folder is `playchess2earn` while
the GitHub repo is `playchess2earn-front`; this repository's folder must be exactly
`playchess2earn-back`, because with no `settings.gradle` the folder name becomes the Gradle project
name and the boot jar's filename, which several scripts glob for.

## Ask the developer for these — they are not in git and never will be

- The three placeholder `.env` values above, and `credentials.json`.
- Whether to take the owner's fuller `.env` (it carries ~30 more keys the example leaves blank:
  mail, LiveKit, Gemini, CORS, Confluence) or only those three.
- A **Jira account** on `e2e4.atlassian.net` with write access to project **EG**.
- Whether a dev database dump is coming, or an empty `./data` is fine.
- Which deploy hosts and stands are off limits — `scripts/deploy.sh`, `scripts/gcp-stand.sh` and
  `scripts/e2e-cluster.sh` all talk to real infrastructure.

## Before the first commit

**CI does not run.** GitHub Actions has been dead in both repos since 2026-10-23 on an org billing
failure. Pushes still create runs and every one goes red in seconds with *"The job was not started
because recent account payments have failed…"*. It is not your code. The **only** gates are the
local hook and `./gradlew test` run by hand, so `--no-verify` is not skipping a formality.

**STOMP destinations are a server allow-list.** A topic the back has not allow-listed returns an
ERROR frame that closes the whole socket, and the client then reconnect-loops. The back change — the
matcher plus its row in `WebSocketMessageAuthorizationTest` — ships *and deploys* before the front
subscribes. Deploy order is written per ticket and is not always back-first: read the ticket.

**Before your first migration**, re-read CLAUDE.md § Migrations. The one rule that cannot be
recovered from: the version number is taken at **push** time, not when you start writing. Work under
`V000__name.sql`, and after `git pull --ff-only` rename it to the next free number — read the head
from the directory, never from a document.

Everything else about committing here — trunk discipline, claiming the ticket before the first edit,
the `GR-` game-rules contract, the commit-message shape — is in CLAUDE.md, which you read in step 0.
Run `git log -5 --format='%s'` before writing the first one.

## Symptoms — read this before debugging

| What you see | What it actually is |
|---|---|
| `Could not find com.playchess2earn:scalachess-wrapper_3:0.0.1`, mavenCentral and jitpack listed | `sbt publishM2` never ran. Check `~/.m2` (step 3). Not a network problem. |
| `invalid source release: 21`, or an inconsistent JVM-target message | `JAVA_HOME` points at the wrong JDK. Nothing here declares a toolchain. |
| `required variable POSTGRES_USER is missing a value` | `.env` is missing or empty. Note the opposite case is silent: placeholders pass. |
| `network pc2e_edge declared as external, but could not be found` | `docker network create pc2e_edge`, once per machine. |
| A Ryuk pull failure at the very first test | `TESTCONTAINERS_HUB_IMAGE_NAME_PREFIX` without `TESTCONTAINERS_RYUK_DISABLED=true`. Set both or neither. |
| `analysis-engine` restart-loops, `pc2e` never starts, no error names an engine | x86-64-only Fairy-Stockfish on arm64. Skip the service or pin `platform: linux/amd64`. |
| `cannot execute binary file: Exec format error` during the `pc2e` image build | The Dockerfile downloads a linux-x64 JDK. Use `./gradlew bootRun` instead of building the image. |
| `401 UNAUTHORIZED` pulling `quay.io/minio/minio`, then `egress` never starts | Nobody can pull those anonymously today. Leave minio / minio-init / egress out. |
| `toomanyrequests: You have reached your unauthenticated pull rate limit` | `docker login`, or use the CI mirror pair from step 6. |
| A cluster of Spring context-load failures mid-suite, or `Java heap space` | The Gradle **test worker's** heap, sized in `build.gradle.kts`. Docker Desktop's memory slider does nothing for it. |
| Containers dying, or a container exiting 137 | Docker Desktop itself is out of memory — raise it to 8 GB. |
| `Could not find a valid Docker environment` at the first test | Testcontainers cannot see the socket. Docker Desktop needs nothing; colima/OrbStack need `DOCKER_HOST`. |
| A `credentials.json` **directory** appeared in the repo root | Docker created it because the file was missing. `rmdir` it, get the real file, recreate the stack. |
| An env var you set in `.env` changes nothing **in the container** | It is not listed under `pc2e`'s `environment:` in `docker-compose.yml`. Under `./gradlew bootRun` it does reach the app. |
| The kotlin-style reminder never appears after an edit | `jq` is missing; the PostToolUse hook exits 0 silently. `brew install jq`. |

## Finish

Report: what you installed, what each gate printed, whether `gameRulesTest` and the full suite were
green, what is still missing, and exactly what you need from the developer. Then stop — do not start
a ticket in the same session.
