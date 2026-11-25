# The e2e job: finish → rematch → round 2 → timeout → round 3 → no first move

`.gitlab-ci.yml` has two jobs. `test` runs the suite and builds the boot
jar; `e2e` boots that jar in its job container — a real Postgres and Redis as
job services, two service accounts provisioned at boot — and plays
`e2e/rematch.js` against it with k6, over REST and raw STOMP, the way a client
plays, then a whole real game (`e2e/long-game.js`, below). It runs on every
push to `main` that touches what it reads, after `test`.

What it reaches that the suite cannot: a whole application context (there is
no `@SpringBootTest` in the repo), the WebSocket handshake, the broker, the
scheduled timer sweep, and the frames as a client actually receives them —
including their order.

## The scenario

One board between the two service accounts, a 4-second lobby clock. White
and black name the two players by their seats in round 1: every rematch
swaps the seats (EG-501), so black has white in round 2.

| # | step | what must be true |
|---|---|---|
| 1 | snapshot on SUBSCRIBE | round 1, no moves, both clocks full, score nil-nil, white's first move due (`fmd`) within `fmw` = `FIRST_MOVE_MS` |
| 2–4 | e4, e5, Nf3 | `START` until black's first move, `PROGRESS` from it, the side to move; `fmd` after e4 (black's due), none after e5 |
| 5 | black resigns | `RESIGN`, white won, `cr=RESIGNATION`, `cb=<black>`, score 1–0 |
| 6 | black offers a rematch | a full frame with `ro=true`, `on=<black>`, still round 1 |
| 7 | white confirms | round 2, `START`, no moves, the start position, nothing of the last ending (`w`/`cr`/`cb`/`ro`/`on` absent), the seats swapped (`wp=<black>`, `bp=<white>`, the lobby the same way), the new white's first move due, the score with its players (0–1 as they sit now), clocks full |
| 8–9 | e4 by black, e5 by white | `PROGRESS` again; nobody moves after that |
| 10 | the new white's clock runs out | `TIMEOUT`, black won, `wt=0`, score 0–2 (both rounds white's of round 1), the frame within `CLOCK_MS + SLACK_MS` of the last move |
| 11 | black offers, white confirms | round 3, the seats back, `START`, score 2–0, white's first move due (`fmd`) |
| 12 | nobody moves | `CANCEL`, `cr=NO_FIRST_MOVE`, `cb=<white>`, no winner, still 2–0, within `FIRST_MOVE_MS + SLACK_MS` of the round's start (EG-492, GR-CLOCK-07) |

Then over REST: `GET /game/{id}` (round 3, `CANCEL`, `NO_FIRST_MOVE`, 2–0) and
`GET /game/{id}/rounds` (three rounds: `RESIGN`/white/3 moves, `TIMEOUT`/black/2
moves, `CANCEL`/`NO_FIRST_MOVE`/white named/no moves — each with the seats it
was played in).

The driver is an ordered list of steps consumed one per frame from the head:
a frame matches the head step's `when` or it is ignored. That is what makes
repeated frames harmless — the snapshot arrives once per subscribed socket,
an evaluation frame repeats a move's ply — and what keeps two sends apart.
Every step is keyed on a distinct (round, ply, status), so each fires once.

Knobs (environment): `CLOCK_MS` (4000 — one lobby clock governs both rounds:
round 1's budget between frames as much as round 2's way of ending),
`SLACK_MS` (6000 — how late the timeout frame may be; the sweep runs every
second), `FIRST_MOVE_MS` (30000 — the server's `GAME_FIRST_MOVE_TIMEOUT`; the
job boots the jar with `PT5S` and sets 5000), `TIMEOUT_MS` (90000 — the whole
run).

## Reading a red run

The job prints, in order: the failing k6 check by name (`r2/timeout: the
score is 0-2, both rounds won by round 1's white`), the scenario's own lines — a stalled run says which step it
was waiting for and the last frame it saw as JSON — then the last 400 lines
of the application log, also kept as the `e2e-app-log` artifact for a week.
A boot that never came up fails in `Wait for readiness` with the log tail,
and fails at once when the process exits rather than waiting out 180 s.

Round 1 is allowed to end on the clock so that a clock too short for it
fails by name (`r1/resign: the round ended by resignation, not on the clock`)
rather than by a stall.

## Running it by hand

Against the dev stack (its `.env` has `SERVICE_ACCOUNTS`; `ANALYSIS_ENABLED`
may be on there, so evaluation frames are in the mix — which is the proof
that head-matching absorbs them):

```bash
docker run --rm -i --network host \
  -e HTTP_URL=http://localhost:8080 \
  -e SERVICE_ACCOUNTS="$(grep '^SERVICE_ACCOUNTS=' .env | cut -d= -f2- | tr -d '"')" \
  grafana/k6:1.8.1 run --quiet - < e2e/rematch.js
```

The CI boot, reproduced by hand (`scripts/e2e-stack.sh up` below does the same in one
command; the container names here differ from its `pc2e-e2e-*` so the two never
collide). An empty run directory matters: `spring.config.import`
loads a `./.env` from the JVM's working directory:

```bash
docker run -d --name pc2e-ci-pg -p 55432:5432 -e POSTGRES_DB=chess \
  -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=postgres mirror.gcr.io/library/postgres:18-alpine
docker run -d --name pc2e-ci-redis -p 56379:6379 mirror.gcr.io/library/redis:8-alpine
./gradlew bootJar
mkdir -p /tmp/pc2e-local && cd /tmp/pc2e-local && cp <checkout>/build/libs/playchess2earn-back-*-SNAPSHOT.jar .
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out gcp-key.pem
jq -n --arg key "$(cat gcp-key.pem)" '{type:"service_account",project_id:"pc2e-e2e",
  private_key_id:"e2e0000000000000000000000000000000000000",private_key:$key,
  client_email:"e2e@pc2e-e2e.iam.gserviceaccount.com",client_id:"000000000000000000000",
  token_uri:"https://oauth2.googleapis.com/token"}' > gcp.json
SERVER_PORT=8090 SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:55432/chess \
SPRING_DATA_REDIS_PORT=56379 JWT_SECRET_KEY="$(openssl rand -hex 32)" \
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_ID=e2e-client-id.apps.googleusercontent.com \
LIVEKIT_URL=http://127.0.0.1:7880 LIVEKIT_KEY=e2e LIVEKIT_SECRET=e2e \
GCP_CREDENTIALS_LOCATION=file:/tmp/pc2e-local/gcp.json \
STOMP_RELAY_ENABLED=false ANALYSIS_ENABLED=false GEO_ENABLED=false GORUSH_URL= SPRING_MAIL_HOST= \
CORS_SUBDOMAINS=http://localhost:8090 \
SERVICE_ACCOUNTS='e2e-white@ci.invalid:ci-white-9f2c1a7b,e2e-black@ci.invalid:ci-black-4d8e3f60' \
java -jar playchess2earn-back-*-SNAPSHOT.jar
```

then the `docker run … k6 …` above with `HTTP_URL=http://localhost:8090`.

What the context refuses to start without, and what this boot gives it: a
JWT secret of 32+ bytes, a non-blank Google client id, a LiveKit URL with an
http(s) scheme (blank is fatal, `ws://` is rejected by the client, unreachable
is fine — nothing dials it at boot), and a Google service-account JSON that
parses (the throwaway key above; nothing calls Google). Everything else has
a safe default.

## What it found on its first runs

Round 1's last evaluation frame — published while the board was still
round 1, delivered after the rematch's frames had overtaken it. The server
gates the write on the round, but the publish is asynchronous, and two
threads race to the broker. A client that merged it read a round change
back: the last ending on the result card again, the board swapped for the
old round's. The client now drops a frame whose round is behind the one it
holds (front `b0a9438a`).

## Driving the web client (Patrol pilot)

The front repo's Patrol test drives the real Flutter web client as white;
three pieces here give it a backend and an opponent. None of them changes the
backend, and none of them uses `SERVICE_ACCOUNTS` — a service account plays
only other service accounts, so the client could never sit down against one.

`scripts/e2e-stack.sh up|down|status` — the CI boot above as one command, on
ports of its own so it runs beside the dev stack: `pc2e-e2e-pg` and
`pc2e-e2e-redis` containers, fresh secrets, the jar booted from an empty
directory under `env -i` (nothing from the calling shell reaches it), the
readiness wait with the log tail on failure. `up` is idempotent (a running
stack is kept), `down` kills the JVM it started and removes both containers
(and the chain's, when there is one: `E2E_CHAIN=anvil`, below).

| variable | default | |
|---|---|---|
| `E2E_HTTP_PORT` / `E2E_PG_PORT` / `E2E_REDIS_PORT` | 18080 / 15432 / 16379 | |
| `E2E_STATE_DIR` | `/tmp/pc2e-e2e` | `app.pid`, `app.log`, `run/` (the JVM's working directory) |
| `E2E_CONTAINERS` | 1 | 0: use whatever listens on the two ports (CI job services) |
| `E2E_READY_TIMEOUT` | 180 | seconds |
| `JAR` | the one `build/libs/playchess2earn-back-*-SNAPSHOT.jar` that is not `-plain` | |
| `CORS_SUBDOMAINS` | `http://localhost:18090` | where `patrol test --web-port 18090` serves the app |
| `E2E_CHAIN` | empty | `anvil`: an Ethereum chain of its own and the jar's wallet on it ("A wallet with a live chain" below) |
| `E2E_MONEY_ENFORCE` | `false` | `true` moves real money (`MONEY_ENFORCE`), for a scenario that stakes it |
| `E2E_SPONSOR_ENFORCE` | `false` | `true` lets brand money move too (`SPONSOR_ENFORCE`, ANDed with `MONEY_ENFORCE` as in production): a launch holds its fee and missions, a mission pays from that hold — for `e2e-sponsor.sh`'s `missions`, `owner` and `campaign` |

`scripts/e2e-accounts.sh` — two ordinary players through the public API:
`POST /auth/signup`, the `EMAIL_CONFIRM` token read from the `tokens` table
(the mail goes nowhere), `GET /user/confirm`, `POST /auth/login`,
`POST /user/@me/onboarding/complete`, then `GET /user/@me` to see
`onboardingCompletedAt` set (what the client's router gates on). An e-mail
already registered is confirmed if a token is still waiting and signed in, so
it can run any number of times. It prints `export` lines for `eval`, or
appends to `$GITHUB_ENV` when that is set: `E2E_WHITE`, `E2E_BLACK`
(`email:password`), `E2E_WHITE_NICKNAME`, `E2E_BLACK_NICKNAME`. Any other
answer fails with its status and body.

| variable | default |
|---|---|
| `HTTP_URL` | `http://localhost:18080` |
| `PSQL` | `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA` (in CI: `psql -h postgres -U postgres -d chess -tA` with `PGPASSWORD`) |
| `E2E_WHITE_EMAIL` / `E2E_WHITE_NICKNAME` | `e2e-white@ci.invalid` / `e2eWhite` |
| `E2E_BLACK_EMAIL` / `E2E_BLACK_NICKNAME` | `e2e-black@ci.invalid` / `e2eBlack` |
| `E2E_PASSWORD` | `E2e-Play-9f2c1a7b` (the policy: 8+, both cases, a digit or a symbol) |

`e2e/black.js` (k6 1.8.1) — the opponent. It deletes its own waiting lobbies
from an earlier run, posts a public free game with the black seat taken
(`{bet: 0, time: CLOCK_MS, timeIncrement: 0, timeLimit: LIMITED, variant:
CLASSIC, recordable: false, side: BLACK, type: PUBLIC}`, so whoever joins is
white and a free game needs no recording), prints `E2E_LOBBY_ID=<id>`, keeps
a STOMP session open (the lobby row shows it online) and polls the lobby
until it is accepted. Then it subscribes to the game and plays the scenario
`E2E_SCENARIO` names, one step per frame as in `e2e/rematch.js` (a frame the
head step does not want is ignored; every step lets an ending through, so a
board that ends where a move was expected fails by name):

| scenario | what black does | what it expects |
|---|---|---|
| `first-game` (default) | answers e2e4 → e7e5, g1f3 → b8c6, f1c4 → g8f6 | white resigns: `RESIGN`, black by `RESIGNATION`, six plies |
| `rematch` | the first game; accepts white's rematch (`CONFIRM REMATCH` on the full frame with `ro`, `on=<white>`); round 2 seats it at white (EG-501): it opens e2e4, answers e7e5 with g1f3, and resigns after b8c6; offers the next rematch; round 3, the seats back: answers e2e4 | round 2 and 3 open as full `START` frames with no moves, the start position, nothing of the last ending, each round's seats and the score with its players (1–0 as round 2 seats them, 1–1); round 2 ends `RESIGN`/black, the client winning as black; round 3 ends `RESIGN`/black, score 1–2; three rounds on record |
| `takeback` | answers e2e4, leaves g1f3 unanswered, grants white's takeback (`CONFIRM REVERT_MOVE` on `OFFER_REVERT_MOVE`), answers d2d4 → d7d5, leaves white's draw offer standing | the `REVERT_MOVE` frame is back at ply 2 after e7e5 with white to move; white resigns over the offer: `RESIGN`, black, four plies, no offer left on the row |
| `phone` | answers e2e4 → e7e5 and g1f3 → b8c6, leaves white's draw offer standing, accepts white's rematch; round 2 seats it at white: it opens e2e4 and resigns after e7e5 | white resigns over the offer: `RESIGN`, black, four plies, the offer gone; round 2 ends `RESIGN`/black, the client winning as black, score 1–1; two rounds on record. Every action comes from the phone layout's controls (EG-565) |
| `crazyhouse` | posts a crazyhouse game; answers e2e4 → d7d5 and e4d5 → d8d5, then white's drop P@e3 with its own, P@e4 (`{"t":"e4","u":"P@e4","n":6}`), and resigns once it lands | each drop's frame carries it as scalachess writes it — `u` and `s` `P@e3`, `d` true, no `f`, `t` its square — and the FEN with both hands after the eighth rank; the game ends `RESIGN`, white, six plies, score 1-0 |

Each scenario ends by checking `GET /game/{id}` (round, plies, ending, score)
and `GET /game/{id}/rounds` (each round's status, winner and move count).
Exit 0 then, non-zero on anything else: an unscripted white move (named, with
its ply), another ending, an error frame, nobody in the white seat within
`ACCEPT_TIMEOUT_MS`, or the whole run outliving `TIMEOUT_MS` (it says which
step it was waiting for). A lobby nobody accepted is deleted on the way out;
a board that failed mid-game is resigned (or aborted before ply 2) from
black's side. Every step is logged with a timestamp. The front repo's
`tool/e2e_web.sh` picks the scenario from the test file's marker line
(`// e2e-needs: black rematch`).

| variable | default | |
|---|---|---|
| `HTTP_URL` / `WS_URL` | `http://localhost:18080` / `HTTP_URL` as ws + `/ws/websocket` | |
| `E2E_BLACK` | — (required) | `email:password` |
| `E2E_SCENARIO` | `first-game` | `first-game`, `rematch`, `takeback`, `phone` or `crazyhouse` |
| `E2E_WHITE_NICKNAME` | — | when set, the player who sits down must be them |
| `CLOCK_MS` | 900000 | the lobby clock; long, so nothing times out while the client compiles and plays |
| `ACCEPT_TIMEOUT_MS` | 900000 | a first debug compile of the web app can take ten minutes |
| `TIMEOUT_MS` | 1200000 | the whole run |
| `POLL_MS` | 1000 | how often the lobby is asked whether it was accepted |

By hand (the stack came up in ~14 s from nothing, the accounts in under a
second, a scripted game against a k6 white in ~4 s):

```bash
scripts/e2e-stack.sh up
eval "$(scripts/e2e-accounts.sh)"
docker run --rm -i --network host -e HTTP_URL=http://localhost:18080 \
  -e E2E_BLACK -e E2E_WHITE_NICKNAME grafana/k6:1.8.1 run --quiet - < e2e/black.js &
BLACK_PID=$!
# … run the Patrol test as $E2E_WHITE against http://localhost:18080 …
wait "$BLACK_PID"         # black's exit code is the verdict on the backend's side
scripts/e2e-stack.sh down
```

### A brand for the sponsor page (scripts/e2e-sponsor.sh)

`scripts/e2e-sponsor.sh <role>` seeds what the client's sponsor E2E draws, on
top of `e2e-accounts.sh`'s players: black runs the brand, white won its last
event, and the role word says what else white is to the brand and what else the
brand has going on (EG-612). The roles are `visitor member owner campaign admin
missions packages`. Any other word, or none, exits 1 with a usage line before
anything is read or written.

Every role starts from the same base. Through the API, as black: a name on the
profile (`PUT /user/@me`, the rest of the form sent back as read), messages
from everyone (`GET`, then `PUT /user/@me/settings` with `messagePolicy:
EVERYONE`), the brand (`POST /brands`, the derived slug read back), its perk and
accent (`PUT /brands/{slug}`), three public tournaments with `sponsorId` (`POST
/tournaments`, two hours out, 60 minutes, 3+2). By SQL what no endpoint does on
this stack: verifying the brand (before the tournaments — only a VERIFIED brand
may be named on one), the past event's state, pool and winner, the live event's
clock and white's avatar. Team seats are SQL as well, though `POST
/brands/{slug}/members` would add them: that also leaves white a "you were
added" notification. Their ids come from `sponsor_members_seq`, moved past the
table first and never backwards.

| what | state |
|---|---|
| brand "Nordwing E2E" | `AVIATION_TRAVEL`, VERIFIED, `sponsor_since` 200 days ago, perk `NW-E2E15` for 30 days, accent `#c9d645`, black OWNER and billing |
| person | black: `name` "Maja Lindqvist", `acceptsMessages` true |
| upcoming: "Nordwing Weekly Arena #12" | SCHEDULED, starts in two hours, in no campaign |
| past: "Nordwing Weekly Arena #11" | COMPLETED three days ago; `sponsor_amount` 1500.00 — a FREE event's pool *is* its sponsor amount (`TournamentPrizes.poolFor`), and with `SPONSOR_ENFORCE` off the create zeroes it — split 1000/500; white place 1 with `avatar_url`, black place 2 |
| live: "Nordwing Lunch Blitz" | RUNNING since now, ends in 45 minutes, nobody entered |

The live event is safe to leave running: the lifecycle tick cancels an
underfilled tournament only when it would start it (SCHEDULED at its start
time). A RUNNING one is left alone until `ends_at`, the arena pairs nobody out
of an empty field, and the start-time check still queued two hours out finds it
no longer SCHEDULED. After 45 minutes it finishes and drops into the past list
with no winner.

On top of the base, each role adds:

| role | what it adds |
|---|---|
| `visitor` | nothing: white only visits the page |
| `member` | white in `sponsor_members` as FINANCE, not billing, accepted (`GET /brands` as white lists the brand with `myRole: FINANCE`) |
| `packages` | nothing: white has no brand (`GET /brands` as white is `[]`), and the `series` package is checked to be self-serve |
| `missions` | black funded $2,000; "Nordwing Puzzle Week" opened (no boost, $450 for missions), the past event put in by SQL at no boost (the add endpoint takes only SCHEDULED events, and a FINISH_EVENT mission must name an event of its own campaign, EG-603), three missions bought with no reputation or account-age floor — M1 PUZZLE_STREAK to two days, $5 out of $100; M2 SOLVE_PUZZLE, $2 out of $300; M3 FINISH_EVENT on the past event, $5 out of $50 — and launched. Black holds one PAID claim on M3, by SQL and for display only (no money moves), so the past event's payout line has something to say. White's puzzle day is cleared and two puzzles pinned for it (below); its first place on the past event, settled and now a campaign event, is what offers it the media consents |
| `owner` | white an OWNER, black still the billing one; black funded $1,000; "Nordwing Autumn Cup" (one SOLVE_PUZZLE, $1 out of $100) launched, holding $110 of black's ($100 for missions and the 10 % fee); the draft "Nordwing Quiz Drive" ($500 of boosts) with a BRAND_QUIZ mission bought with no reward and no budget, as the cabinet sends it (EG-615), its five codes `NW-QUIZ-E2E-01`…`05` pasted and a two-question quiz submitted, so the draft reads `QUIZ_NOT_REVIEWED` |
| `campaign` | white an OWNER, black still the billing one, funded $5,000; the draft "Nordwing Series E2E" on the `series` package, $1,000 of boosts and $400 for one SOLVE_PUZZLE mission ($2 out of $400) — under the package's $2,500 floor on purpose (`BELOW_PACKAGE_MINIMUM`); "Nordwing Juniors Open", created through `POST /tournaments` with `youth: true` and SCHEDULED three hours out, which that money mission keeps out of the campaign (`YOUTH_MONEY_MISSION`) |
| `admin` | white an ADMIN (a `user_roles` row; roles are read from the database on every request) and an ANALYST of the brand; black's second brand "Skyline E2E" (TECH) registered and submitted for review; "Nordwing Quiz Drive" as for `owner` |

**Money on the stack.** `missions`, `owner` and `campaign` launch a campaign,
and a launch holds money only when the stack enforces both kinds: boot it with
`E2E_MONEY_ENFORCE=true E2E_SPONSOR_ENFORCE=true`. `scripts/e2e-stack.sh` passes
`E2E_SPONSOR_ENFORCE` (default `false`) through as `SPONSOR_ENFORCE`, which the
server ANDs with `MONEY_ENFORCE` as in production. With either off a launch
holds nothing, and the seed reads gate 5 back and fails, naming both flags. The
other four roles run with both off.

**Who pays.** A launch holds the billing member's balance whoever presses it,
and the brand page's person is whoever bills. So black stays billing in every
role, and `campaign` funds black although its test launches as white: a test
that watches a launch take money reads black's balance, not white's.

**The puzzles (`missions`).** White's `puzzle_stats` row is deleted (no streak,
nothing solved today), its puzzle rating set to 2390, and the two lowest seed
mate-in-ones it never attempted moved to 2390 too. `/puzzles/free` draws from
±200 around the player's rating, capped at 2400, above the whole seed bank, so
those two are all it can serve; the seed asserts exactly two enabled, never
attempted puzzles sit in [2190, 2400]. That band is `PuzzleProperties`'
defaults (`ratingBand` 200, `maxRating` 2400): if they change, the seed must
follow. Once both have been served, `/puzzles/free` answers white 503 on that
stack, so a test solves exactly the one it is served. A re-run after a solve
pins the next two along. Over HTTP, as white: `POST /puzzles/free` →
`{id, current: {ordinal, fen, ply, …}}`; pick the pair whose FEN equals
`current.fen`; `POST /puzzles/sessions/{id}/move` with `{"ordinal": 0, "ply":
0, "uci": "<uci>"}` → `{correct: true, solved: true, …}`. That first solve of
the day takes M1 to 1/2 and gives M2 a claim to collect, after which the card's
meter reads `E2E_SPONSOR_FUND_LEFT` / `E2E_SPONSOR_FUND_TOTAL`. (Until EG-614
no free solve counted for SOLVE_PUZZLE: the day's-first flag was read after the
stats row's save had already overwritten it.)

Every role reads its seed back over the API — as a visitor, as black or as
white, whoever the test will be — and fails loudly on anything amiss; the base
ends by reading `GET /sponsors/{slug}` as a visitor and fails unless the brand
is verified, the person accepts messages and the three events sit in their
lists with white as the past one's winner. It runs again on the same stack
harmlessly, a role at a time, and prints the same exports: brands, events,
campaigns and missions are found by name and reused, a launched campaign is not
launched again, balances are topped up to their figure rather than added to,
and the SQL state is written again (the live clock restarts). Like
`e2e-fund.sh` it refuses a database with more than ten users. Stdout is
`export` lines only, for `eval`. The front's `tool/e2e_web.sh` takes the role
from the test file's `// e2e-needs: sponsor <role>` line and forwards every
output as a `--dart-define`. Every role prints:

| variable | value |
|---|---|
| `E2E_SPONSOR_SLUG` | the brand's slug as the server derived it (`nordwing-e2e`) |
| `E2E_SPONSOR_NAME` | `Nordwing E2E` |
| `E2E_SPONSOR_PERSON_NAME` | `Maja Lindqvist` |
| `E2E_SPONSOR_PERK` | `NW-E2E15` |
| `E2E_SPONSOR_UPCOMING` / `E2E_SPONSOR_PAST` / `E2E_SPONSOR_LIVE` | the three events' names |
| `E2E_SPONSOR_UPCOMING_ID` / `E2E_SPONSOR_PAST_ID` / `E2E_SPONSOR_LIVE_ID` | their tournament ids |
| `E2E_SPONSOR_WINNER_AVATAR` | white's avatar URL |

And by role (`visitor`, `member` and `packages` print nothing more):

| role | variable | value |
|---|---|---|
| `missions` | `E2E_SPONSOR_CAMPAIGN` / `E2E_SPONSOR_CAMPAIGN_ID` | `Nordwing Puzzle Week` / its id |
| | `E2E_SPONSOR_PUZZLE_A_FEN` / `E2E_SPONSOR_PUZZLE_A_UCI`, `E2E_SPONSOR_PUZZLE_B_FEN` / `E2E_SPONSOR_PUZZLE_B_UCI` | the two pinned puzzles: what `current.fen` reads, and the mating move |
| | `E2E_SPONSOR_REWARD` | `2`, M2's reward |
| | `E2E_SPONSOR_FUND_LEFT` / `E2E_SPONSOR_FUND_TOTAL` | `398` / `400`: what white's mission card meter reads once M2 is collected. It sums each mission on the live event's card once — M1's fund untouched by a streak still short of its bar, M2's less one reward — out of both budgets; M3 sits on the past event's card |
| | `E2E_SPONSOR_PAST_PAID` | `5`, the past event's paid total |
| `owner` | `E2E_SPONSOR_LAUNCHED` | `Nordwing Autumn Cup` |
| | `E2E_SPONSOR_LAUNCH_RESERVE` | `110.00`, what the launch held, as the brand's statement has it (the `CAMPAIGN_RESERVED` row) |
| | `E2E_SPONSOR_QUIZ_CAMPAIGN` / `E2E_SPONSOR_QUIZ_CAMPAIGN_ID` | `Nordwing Quiz Drive` / its id |
| `campaign` | `E2E_SPONSOR_CAMPAIGN` / `E2E_SPONSOR_CAMPAIGN_ID` | `Nordwing Series E2E` / its id |
| | `E2E_SPONSOR_YOUTH_EVENT` | `Nordwing Juniors Open` |
| | `E2E_SPONSOR_SERIES_MIN` | `2500`, the `series` package's floor as `GET /sponsors/packages` has it |
| `admin` | `E2E_SPONSOR_PENDING_BRAND` / `E2E_SPONSOR_PENDING_SLUG` | `Skyline E2E` / `skyline-e2e` |
| | `E2E_SPONSOR_QUIZ_CAMPAIGN_ID` | Quiz Drive's id |
| | `E2E_SPONSOR_QUIZ_TITLE` | `Know your Nordwing routes` — with no comma on purpose: a comma inside a `--dart-define` value splits it |

| variable | default | |
|---|---|---|
| `E2E_BLACK`, `E2E_WHITE_NICKNAME`, `E2E_BLACK_NICKNAME` | — (required) | from `e2e-accounts.sh` |
| `E2E_WHITE` | — (required by every role but `visitor` and `member`) | from `e2e-accounts.sh` |
| `HTTP_URL` / `PSQL` | as for `e2e-accounts.sh` | `e2e-fund.sh`, which the funding goes through, gets the same `PSQL` |
| `E2E_SPONSOR_WINNER_AVATAR` | `https://avatars.e2e.invalid/winner.png` | a host that never resolves: the client's fallback shows, the same on every run, with no network |

The wire mapper leaves nulls out, so a past row nobody won has no
`winnerNickname`/`winnerAvatarUrl` keys at all, and a person with no avatar no
`avatarUrl`.

```bash
E2E_MONEY_ENFORCE=true E2E_SPONSOR_ENFORCE=true scripts/e2e-stack.sh up   # both only for missions, owner and campaign
eval "$(scripts/e2e-accounts.sh)"
eval "$(scripts/e2e-sponsor.sh owner)"    # or any other role
curl -s "http://localhost:18080/sponsors/$E2E_SPONSOR_SLUG" | jq .
scripts/e2e-stack.sh down
```

### A guilty engine verdict (scripts/e2e-fairplay.sh)

`scripts/e2e-fairplay.sh accused|victim` puts one of `e2e-accounts.sh`'s players
under a guilty ENGINE_ASSISTANCE verdict about a real staked round, for the
client's lock-screen, appeal and refund E2E. The stack must run with
`E2E_MONEY_ENFORCE=true`: a refund pays only on a round the ledger settled, and
without enforcement none is.

1. `e2e-fund.sh` gives both players $20, and `e2e/staked-round.js` (k6) plays a
   $10 challenge: 1.e4 e5, and the loser resigns. The round settles at stake
   10.00 and rake 0.50, and the script checks that it did.
2. It registers five more players through `e2e-accounts.sh` (`e2eMod1`…`e2eMod5`,
   `e2e-modN@ci.invalid`, the players' password) and grants them `MODERATOR`
   in `user_roles`. Becoming one through `POST /tribunal/moderator` takes a
   500-game, six-month-old account and a bond. Seating a reviewer on a panel
   checks only the role.
3. SQL opens the case, because nothing else can: only the detector opens an
   ENGINE_ASSISTANCE case, and it is off (the stack runs without analysis
   too). The row is OPEN, about round 1, closes in 72 hours, and carries the
   detector's figure-free evidence line. The panel is four GUILTY votes, sealed,
   under reviewer names that belong to nobody (`e2eReviewerAda`… — visible in
   the public archive), plus `e2eMod1`'s open seat. The names are fake because
   an appeal seats only moderators who were not on the original panel. With
   four real ones there, the four left would not exist, and the appeal would
   answer 503 `APPEAL_NO_REVIEWERS`.
4. `e2eMod1` votes GUILTY on `POST /tribunal/cases/{id}/vote`. That completes
   the panel, and `resolveOriginal` passes the real sentence: the permanent
   lock, −40 reputation, the clawback of stake plus fee from the accused
   (10.50, `debitUpTo`), the refund to the opponent and the round's annulment.
   The script checks the verdict, the refund row and the open lock.
5. `victim` only: the accused appeals (`POST /tribunal/cases/{id}/appeal`).
   `e2eMod2`…`e2eMod5`, the only moderators left to seat, are the fresh panel,
   and all four vote NOT_GUILTY. `undoVerdict` then lifts the lock, gives the
   accused the clawback back (EG-571) and tells the opponent, who keeps the
   refund. The script checks that the archive row is overturned.

| role | accused | white sees |
|---|---|---|
| `accused` | white (won the round as white) | the lock screen; files the appeal and votes the panel in itself |
| `victim` | black (won the round as black) | the refund, the "verdict overturned" notification, the archive's "Overturned on appeal" |

Not idempotent: every run plays a new round and opens a new case. Run it once
on a fresh stack. It refuses a database that already has more than five
users, since it adds five. Stdout is `export` lines only, for `eval`:

| variable | value |
|---|---|
| `E2E_FAIRPLAY_ROLE` | `accused` / `victim` |
| `E2E_FAIRPLAY_CASE_ID` | the convicted case |
| `E2E_FAIRPLAY_GAME_ID` | the round's game |
| `E2E_FAIRPLAY_ACCUSED` / `E2E_FAIRPLAY_OPPONENT` | the two nicknames |
| `E2E_FAIRPLAY_CLAWBACK` / `E2E_FAIRPLAY_REFUND` | `10.50` / `10.50` with both players funded |
| `E2E_FAIRPLAY_ACCUSED_AVAILABLE` / `E2E_FAIRPLAY_OPPONENT_AVAILABLE` | each one's available balance once the seed is done: `accused` 19.00 / 20.50; `victim` 29.50 / 20.50 (the accused paid back on the overturn) |
| `E2E_FAIRPLAY_PANEL` | the appeal panel's e-mails, comma-separated (password: `E2E_PASSWORD`) |
| `E2E_FAIRPLAY_APPEAL_ID` | `victim`: the appeal that overturned the verdict; empty for `accused` |

```bash
E2E_MONEY_ENFORCE=true scripts/e2e-stack.sh up
eval "$(scripts/e2e-accounts.sh)"
eval "$(scripts/e2e-fairplay.sh accused)"    # or victim
curl -s "http://localhost:18080/tribunal/archive/$E2E_FAIRPLAY_CASE_ID" | jq .
scripts/e2e-stack.sh down
```

### A wallet with a live chain (E2E_CHAIN=anvil)

`E2E_CHAIN=anvil scripts/e2e-stack.sh up` gives the stack an Ethereum chain of
its own, so that a withdrawal is approved, broadcast and credited for real, for
the client's wallet and KYC E2E (EG-592). Without the knob none of this happens,
and the jar boots with the same environment as before, byte for byte.

What `up` adds, in this order:

1. **`pc2e-e2e-anvil`.** The Foundry image pinned by digest (`ANVIL_IMAGE`,
   Anvil 1.7.1), published on `127.0.0.1:${E2E_ANVIL_PORT:-18545}`. Chain id
   31337, a block every second (`--block-time 1`), Anvil's public mnemonic, and
   the snapshot directory on a tmpfs as in the dev stack. `up` waits up to 30 s
   for `cast block-number` to answer inside the container.
2. **The two mock tokens, before the jar boots.** The jar's sweeper sends from
   account #0 too, and the token addresses are that account's nonces 0 and 1.
   - `up` refuses a chain where account #0 has already sent something.
   - It deploys `scripts/local-crypto/MockErc20.bin` with `cast send --create`,
     the constructor's arguments appended (`cast abi-encode
     "constructor(string,string)" "USD Coin" "USDC"`, then `"Tether USD"
     "USDT"`). The bytecode is committed, so there is no forge, no solc and no
     download (`scripts/local-crypto/README.md` says how to regenerate it).
   - It checks that both addresses carry code, mints 1,000,000 of each token to
     the hot wallet, and checks the balances.
   - A chain that already has both tokens (the JVM died, the container was
     kept) is used as it is.
3. **The jar, with this on top of the environment above:**

| variable | value |
|---|---|
| `CRYPTO_ETH_ENABLED` | `true` |
| `CRYPTO_NETWORK_MODE` | `TESTNET`: Anvil is a test chain, and a network switched on without a mode refuses to boot |
| `ETH_RPC_URL` | `http://127.0.0.1:18545` (the `E2E_ANVIL_PORT`) |
| `ETH_CHAIN_ID` / `ETH_CONFIRMATIONS` / `ETH_POLL_INTERVAL_SECONDS` | `31337` / `1` / `1` |
| `ETH_HOT_WALLET_ADDRESS` / `ETH_HOT_WALLET_PRIVATE_KEY` | Anvil account #0 |
| `ETH_USDC_CONTRACT` / `ETH_USDT_CONTRACT` | the two mock tokens |
| `ETH_EXPLORER_TX_URL` | empty: the stand has no explorer, so a transaction gets no link |
| `CRYPTO_MASTER_MNEMONIC` | Anvil's, so user N's deposit address is Anvil account #N |
| `CRYPTO_WITHDRAWAL_CHECK_RATE_MS` | `2000` (the default: 60 s), so a test watches a request go from approved to credited |
| `CRYPTO_PAYOUT_HOLD_CHECK_RATE_MS` | `3600000` (the default: 5 min). No wallet test needs a timed hold, and the sweep's backstop also releases a request waiting for the identity check. Run every few seconds, it would release one whether the approval's listener worked or not, and the KYC test would prove nothing. Its boot-time run comes before any request waits |
| `CRYPTO_WITHDRAWAL_AUTO_APPROVE_USD` / `CRYPTO_WITHDRAWAL_CONFIRMATION_ENABLED` | `0` / `false`: every request waits for an admin, and none needs an e-mailed code. `POST /wallet/withdrawal-code` answers 404, so the form shows no code field. These are the defaults, set explicitly so the test does not depend on them |
| `KYC_ALLOWANCE_ENFORCE` / `KYC_ALLOWANCE_LIFETIME_USD` | `true` / `E2E_KYC_ALLOWANCE_USD`, default `100` |
| `PRIVATE_FILES_LOCAL_DIR` | `$E2E_STATE_DIR/run/private`: KYC documents on disk, since the stand has no bucket |

The addresses are Anvil's public defaults, the same ones `application-dev.yml`
names. None of them is a secret:

| what | address |
|---|---|
| hot wallet and deployer (account #0) | `0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266`, key `0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80` |
| USDC (`USD Coin`, 6 decimals) | `0x5FbDB2315678afecb367f032d93F642f64180aa3` |
| USDT (`Tether USD`, 6 decimals) | `0xe7f1725E7734CE288F8367e1Bb143E90bb3F0512` |

Around it:
- **stdout.** `up` prints one line there, `export
  E2E_ETH_RPC_URL=http://127.0.0.1:18545`, for `eval`. Everything else goes to
  stderr, as before.
- **status.** It adds the mode the JVM was booted in (`chain anvil` or `chain
  none`, kept in `$E2E_STATE_DIR/chain`) and the container with its URL. It
  fails when the mode wants a chain that is not running.
- **Modes do not mix.** A running JVM is kept only by an `up` in the same mode:
  one booted without the chain has ETH off and cannot be handed one. One booted
  with it is refused too once `pc2e-e2e-anvil` is gone, since a fresh chain
  would not match its database and nonces. Either way `up` says so and asks for
  a `down`.
- **down.** It always removes `pc2e-e2e-anvil`, whatever `E2E_CHAIN` says and
  whichever run started it.
- **E2E_CONTAINERS=0** covers Postgres and Redis only. The chain is always this
  script's container, since the deploy runs `cast` inside it.
- **Balances** are still seeded by SQL (`e2e-fund.sh`). The deposit monitor
  starts at the chain's head and reads no history.
- **The dev stack's Anvil on :8545 is never touched**: another container name,
  another port, its own chain.

```bash
eval "$(E2E_CHAIN=anvil scripts/e2e-stack.sh up)"
eval "$(scripts/e2e-accounts.sh)"
docker exec pc2e-e2e-anvil cast call --rpc-url http://127.0.0.1:8545 \
  0xe7f1725E7734CE288F8367e1Bb143E90bb3F0512 "balanceOf(address)(uint256)" \
  0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266      # 1000000000000 [1e12]
scripts/e2e-stack.sh status
scripts/e2e-stack.sh down
```

### A wallet seed (scripts/e2e-wallet.sh)

`scripts/e2e-wallet.sh withdraw|kyc` seeds `e2e-accounts.sh`'s two players for
the client's withdrawal and KYC E2E (EG-592): white is a funded player, black
is an admin who can approve or reject what white asks for. The stack must run
with `E2E_CHAIN=anvil` (above): the script reads `GET /wallet/networks` as
white and refuses a stack that does not list ETH, and a database with more than
the two players.

1. White funds $300 through `e2e-fund.sh`, and black gets the `ADMIN` row in
   `user_roles` (roles are read per request, so no new login).
2. `kyc` only. As white, `scripts/e2e-fixtures/kyc-photo.jpg` goes up twice on
   `POST /kyc/documents`: as `ID_DOCUMENT` under the file name
   `passport-front.jpg`, and as `SELFIE` under `selfie.jpg`. Then
   `POST /kyc/submit`.
3. `kyc` only. As black, the script finds white's PENDING verification on
   `GET /admin/kyc?status=PENDING` and rejects it on
   `POST /admin/kyc/{id}/reject` with a reason for the ID alone. A selfie with
   no reason is ACCEPTED, so this is the state a retake starts from. It then
   reads `GET /kyc` as white and checks the verification is REJECTED, the ID
   REJECTED with that reason and the selfie ACCEPTED.
4. The balance is read back from `user_balances` and the allowance from
   `GET /wallet/withdrawal-quote?network=ETH` (`unverifiedAllowanceUsd`), and
   `GET /admin/withdrawals` must answer 200 for black.

| role | white sees |
|---|---|
| `withdraw` | $300.00 available, no KYC (`NOT_STARTED`), a $100.00 allowance without it |
| `kyc` | the same balance, and a rejected verification: ID photo rejected with the reason, selfie accepted |

The `kyc` role needs a jar with the retake carry-over, file names and local
private storage (EG-590, EG-591); `E2E_CHAIN=anvil` supplies the directory.
Not idempotent: every run funds white another $300 and, for `kyc`, files
another verification. Run it once on a fresh stack. Stdout is `export` lines
only, for `eval`:

| variable | value |
|---|---|
| `E2E_WALLET_ROLE` | `withdraw` / `kyc` |
| `E2E_WALLET_ADMIN_EMAIL` | black's e-mail (password: `E2E_PASSWORD`) |
| `E2E_WALLET_AVAILABLE` | white's available balance, `300.00` |
| `E2E_WALLET_ALLOWANCE` | what white may withdraw without KYC, as the quote says: `100.00` (`E2E_KYC_ALLOWANCE_USD`) |
| `E2E_WALLET_DESTINATION` | Anvil account #9, `0xa0Ee7A142d267C1f36714E4a8F75612F20a79720`, for the withdrawal address |
| `E2E_WALLET_RPC_URL` | `http://127.0.0.1:18545` (`E2E_ANVIL_PORT`) |
| `E2E_WALLET_USDT` / `E2E_WALLET_USDC` | the mock tokens' contracts (table above) |
| `E2E_WALLET_KYC_REASON` | `kyc`: the reason black gave for the ID photo |

`scripts/e2e-fixtures/kyc-photo.jpg` is a 480x480 JPEG (the upload needs at
least 400x400), 5.6 KB: a blue gradient with a white card and a darker block
on it. It was made with ImageMagick:

```bash
magick -size 480x480 gradient:'#2f5d8a-#d9e6f2' -fill '#ffffff' -draw 'rectangle 60,140 420,340' \
  -fill '#2f5d8a' -draw 'rectangle 80,170 200,300' -quality 80 scripts/e2e-fixtures/kyc-photo.jpg
```

```bash
E2E_CHAIN=anvil scripts/e2e-stack.sh up
eval "$(scripts/e2e-accounts.sh)"
eval "$(scripts/e2e-wallet.sh kyc)"      # or withdraw
curl -s -H "Authorization: Bearer $(curl -s -XPOST http://localhost:18080/auth/login \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"e2e-white@ci.invalid\",\"password\":\"E2e-Play-9f2c1a7b\"}" | jq -r .accessToken)" \
  http://localhost:18080/kyc | jq .
scripts/e2e-stack.sh down
```

## The long game

`e2e/long-game.js` plays Kasparov - Topalov, Wijk aan Zee 1999 between the two
service accounts, all 87 plies, as fast as the frames come, and black resigns
after 44.Qa7. Every move writes the game's whole SAN list into `games.sans` and
`game_rounds.sans`; both were varchar(255), so the 62nd ply (31...Kxa3, where
the list passes 255 characters) failed on save, nobody was told, and the game
could not go on (EG-500). Three-move scenarios never get near it.

Each ply's frame must carry that ply's SAN; at the end the run reads the record
back: `GET /game/{id}/rounds` (round 1, `RESIGN`, white, the 87 moves in order)
and `POST /game/pgn`, whose movetext is `game_rounds.sans` as stored. The CI
step gives it its own `CLOCK_MS` of ten minutes — the job's 4000 is
rematch.js's, and this run is about the record, not the clock. Against the dev
stack, as for rematch.js:

```bash
docker run --rm -i --network host \
  -e HTTP_URL=http://localhost:8080 \
  -e SERVICE_ACCOUNTS="$(grep '^SERVICE_ACCOUNTS=' .env | cut -d= -f2- | tr -d '"')" \
  grafana/k6:1.8.1 run --quiet - < e2e/long-game.js
```

Against the build before the fix it stalls by name: `still waiting for step
"ply 62 (Kxa3)"`, and the application log has `value too long for type
character varying(255)` under "Unhandled exception from message handler
method".

## The staked series (money on, both sides in k6)

`e2e/staked-rematch.js` plays both sides of a $10 board between two ordinary
players with `MONEY_ENFORCE=true`: three rounds, each escrowed by its own
rematch and settled on it, then a fourth the short player cannot cover. It is
the one check that runs the staked rematch (EG-434, GR-SCORE-08) through the
real broker, the real transaction and the real ledger. White starts with $20,
black with $100; the balances (available / pending) are checked after every
step:

| step | white | black |
|---|---|---|
| start | 20.00 / 0 | 100.00 / 0 |
| white posts the challenge, black joins | 10.00 / 10 | 90.00 / 10 |
| round 1: white resigns | 10.00 / 0 | 109.50 / 0 |
| black offers, white accepts: round 2 escrowed | 0.00 / 10 | 99.50 / 10 |
| round 2, the seats swapped (EG-501): black, white now, resigns | 19.50 / 0 | 99.50 / 0 |
| white offers, black accepts: round 3 escrowed | 9.50 / 10 | 89.50 / 10 |
| round 3, the seats back: white resigns | 9.50 / 0 | 109.00 / 0 |
| black offers, white accepts: refused | 9.50 / 0 | 109.00 / 0 |

The last accept is refused with `STAKE_REFUSED` on white's own
`/topic/user/{id}/game/errors` (GR-INTER-16); any error on the game's topic or
on black's fails the run. Afterwards the wrapper checks the database: each
round's row keeps what it settled for (GR-SCORE-09 — stake 10.00, rake 0.50,
settled) and the seats it was played in (round 2 with black of round 1 at
white), and the ledger holds two `GAME_RESERVE` rows per round under the
board and no `COMMISSION`.

One command, on the throwaway stack:

```bash
scripts/e2e-staked-series.sh --build   # bootJar, stack with E2E_MONEY_ENFORCE=true, players, funding, k6, checks, down
```

`--keep` leaves the stack up; `--no-stack` runs against a backend already
booted with `MONEY_ENFORCE=true` at `HTTP_URL`, with `PSQL` pointing at its
database — which is how the CI `e2e` job runs it, after the rematch scenario,
on the same boot. The job enforces money for both: the rematch scenario's free
board between service accounts never reaches the ledger (`settleRating` returns
before any money on an unrated board). Its players get their own e-mails
(`staked-white@ci.invalid`, `staked-black@ci.invalid`), since the service
accounts hold the `e2e-*` ones.

`scripts/e2e-fund.sh <nickname>=<amount> ...` puts the money there: the stack
has no deposit chain (with `E2E_CHAIN=anvil` it has one, but no deposits are
read from its history) and no `dev` profile (`/dev/wallet/credit`), so it writes
what that endpoint would — the balance row and one `ADJUSTMENT` ledger row
referenced `E2eSeed`, ids from Hibernate's pooled `<table>_seq` sequences. It
refuses a database with more than ten users. `scripts/e2e-stack.sh` passes
`E2E_MONEY_ENFORCE` (default `false`) through as `MONEY_ENFORCE`.

## Related

`scripts/canary.sh` plays the first half of this scenario against production
after a deploy (`docs/deploy-canary.md`); `e2e/rematch.js`, `e2e/long-game.js`
and `scripts/canary.js` carry the same STOMP helpers by hand, on purpose — a
shared module would tie the deploy gate to these files.

## The production topology on one machine (scripts/e2e-cluster.sh)

Everything above boots **one** jar. Production runs **two** pc2e replicas behind
Traefik, with the STOMP relay through Artemis (primary + backup under ZooKeeper,
behind an nginx TCP balancer) — and a sticky cookie that is `Secure`, so over
plain HTTP neither a browser nor k6 sends it back and one player's requests land
on either replica. A whole class of defect lives only there: a scheduled sweep
that runs on both nodes, a cache or a counter kept per process, a frame that has
to cross the broker, a player whose REST call and WebSocket are on different
JVMs. `scripts/e2e-cluster.sh` stands that topology up on one host so those paths
can be driven and the findings turned into tickets (EG-99), and later moved into
CI.

It layers `docker-compose.e2e-cluster.yml` on top of the real
`docker-compose.yml` + `docker-compose.prod.yml`, as its own compose project
(`-p pc2e-cluster`) with its own network, volume and Traefik, so it never
touches the dev stack or another session's e2e stack. What the overlay changes
is only for isolation: a prebuilt image instead of a build, a Traefik whose
router is named `pc2ecluster` and which is constrained to this project's own
containers (the dev Traefik watches every container on the host; two routers of
one name make it drop the route), a named Postgres volume instead of the dev
`./data`, and the services the scenarios do not use (gorush, the analysis
engine, LiveKit) profiled off. LiveKit being absent is deliberate and harmless:
the stale-cleanup reconcile logs a LiveKit WARN and `/admin/games/cleanup`
answers 503 after it has done the abandon — the scheduled sweep swallows it.

```bash
scripts/e2e-cluster.sh build            # image pc2e-cluster:<sha> from a clean clone of origin/main
scripts/e2e-cluster.sh up               # two replicas, Artemis pair, one Postgres + Redis
eval "$(scripts/e2e-cluster.sh env)"    # REPLICA_1_URL / REPLICA_2_URL / TRAEFIK_URL / PSQL / SERVICE_ACCOUNTS / CURL_HOME
scripts/e2e-cluster.sh players 6 t 100  # six funded pairs; prints `export PAIRS=…`
scripts/e2e-cluster.sh k6 e2e/cluster.js -e CLUSTER_SCENARIO=timeout -e WHITE_URL=$REPLICA_1_URL -e BLACK_URL=$REPLICA_2_URL -e PAIRS -e BET=5
scripts/e2e-cluster.sh down             # containers, network and volumes
```

The build mirrors the prod deploy recipe: the Dockerfile COPYs `.git` as a
directory (a worktree's `.git` is a file), so it clones the checkout, checks out
the ref and copies the `scalachess-wrapper` and its module repository in from the
checkout — the wrapper is on no remote. The output goes to a log, unpiped, so a
failed build fails the command. Timers are tunable at `up`:
`E2E_FIRST_MOVE_TIMEOUT`, `E2E_DISCONNECT_GRACE`, and an `E2E_CLUSTER_EXTRA_ENV`
file of `NAME=value` lines for anything else the compose files pass through
(e.g. `GAME_STALE_CHECK_RATE`, `PLAYER_STATS_RECOMPUTE_CRON`); a change is
another `up`, which recreates only what changed.

### Reaching the replicas

- From **inside** the project network (where `k6` runs): each replica by
  container name, `http://pc2e-cluster-pc2e-1:8080` and `-2`; Traefik as
  `http://api.cluster.test` (an alias of the Traefik container, so the router's
  `Host` matches). `scripts/e2e-cluster.sh k6 <script> [-e …]` runs
  `grafana/k6:1.8.1` there.
- From the **host**: Traefik on `127.0.0.1:18180` with `Host: api.cluster.test`,
  or `http://api.cluster.test` under the `CURL_HOME` that `env` exports (a
  `.curlrc` that maps the domain to the port) — which is how
  `scripts/e2e-accounts.sh`, `scripts/e2e-fund.sh` and the other curl scripts
  reach it unchanged.

### Per-player URLs in the k6 scripts

The scripts that drive both players take a server per player, so the two
sides sit on different replicas: `rematch.js`, `long-game.js` and
`staked-rematch.js` each read `WHITE_URL` / `BLACK_URL` (and `WHITE_WS_URL` /
`BLACK_WS_URL`), defaulting to `HTTP_URL`, so their single-stack runs are
unchanged. `black.js` drives one player and keeps `HTTP_URL` as its own server;
its opponent is the new `white.js` (REST + raw STOMP, the white side of every
`black.js` scenario, so the pair plays with no browser), which also takes
`HTTP_URL` — run black on one replica and white on the other.
`scripts/e2e-staked-series.sh` takes `K6_NETWORK` to run k6 inside the cluster
network and passes the per-player URLs through.

### e2e/cluster.js — the cross-replica scenarios

One script, `CLUSTER_SCENARIO` picks the path. White and black are pinned to
replicas with `WHITE_URL` / `BLACK_URL`; `PAIRS` (`w:pw,b:pw;…`, one per VU) or
a single `E2E_WHITE`/`E2E_BLACK` names the accounts; `RECONNECT_URL` is where a
dropped socket comes back. Each scenario drives its path and prints what it saw;
the DB side (one ledger row, one rating, one notification per game) is checked
afterwards with `scripts/e2e-cluster.sh audit <log>`, which reads the
`CLUSTER_GAME=<id>` lines the script prints and lists, per game, the ledger rows
by type, the rating rows, the notifications and the reputation events. A
staked game that settled exactly once reads
`GAME_LOSS×1 GAME_RESERVE×2 GAME_RESERVE_RELEASE×2 GAME_WIN×1`, 2 ratings.

| scenario | what it drives |
|---|---|
| `accept-race` | black accepts on its replica; white subscribes on the other at once, before the async listener wrote the row (`SUB_SWEEP_MS` walks the subscribe across the write window) |
| `timeout` / `first-move` | a staked board per VU, white's clock runs out / nobody moves (EG-492) |
| `late-move` | a staked board per VU; white's clock runs out and white moves `LATE_MS` after it anyway (`INCREMENT_MS` sets the increment): white is refused `GAME_NOT_STARTED`, both see one TIMEOUT at ply 2 with `wt` 0, and the move is never played (EG-516). With `disrupt-on-mark <log> claim` beside it the sweep's claim on every game is held, as a dead replica's would be, so only the move can find the flag |
| `stale-clock` | a board per VU with a short clock (`CLOCK_MS=20000`); white plays 2.Nf3 `STALE_THINK_MS` (8 s) after black's reply, and `disrupt-on-mark <log> stale-clock` puts the clock Redis had before that move back -- the payload's own bytes -- and indexes the game due at once, as a replica that died between the commit and Redis leaves it: white, who has just moved, must not lose on time when its old deadline passes, and black, on move with time left, replies (EG-518) |
| `disconnect` / `reconnect` | black leaves and never returns / returns on the other replica inside the grace window |
| `draw-resign` | black accepts white's draw while white resigns (`RACE=0` is the draw-only control) |
| `takeback-cancel` / `takeback-move` | black grants a takeback while white withdraws it / while a second black tab moves |
| `rematch-both` / `rematch-confirm2` / `rematch-decline` | both offer at once / white confirms from two tabs / confirms in one tab and declines in another |
| `matchmaking` | every VU's two players search through their own replicas; the matcher must pair them with no duplicate or orphan game |
| `chat` | a game line, a refused line and a friend-request notification, all sender and recipient on different replicas |
| `idle` | both sockets quiet for `IDLE_MS` with a given `HB` heart-beat, against Artemis's connection TTL |
| `long` | a whole 87-ply game, a ply every `PLY_MS`, players auto-reconnecting; prints `CLUSTER_MARK=disrupt` so a watcher can kill a replica, restart both, or fail Artemis over mid-game |
| `ghost` | white's replica is killed (no DISCONNECT), white returns on the other replica after `GHOST_AWAY_MS` (25 s), then leaves for good: black must see white go offline within `DETECT_MS` (45 s) of leaving, and win by forfeit `GRACE_MS` after white left or after the crash was found, whichever is later (EG-504). With `GHOST_AWAY_MS` past `DETECT_MS` the crash is found while white is away, and white's return must stand the window down |
| `maintenance` | the wall goes up (`disrupt wall`) with white to move on a short clock: no game may end behind it; once it is down (and through the 30 s resume grace) the game goes on with white's time as the wall found it, and white mates (EG-505). `AFTER_WALL=flag`: white never moves again and loses on time only after the grace and the time it had at the wall; `WALL_AWAY=black`: black leaves as the wall goes up and returns past its grace window without forfeiting |
| `cap` | `SESSIONS` anonymous STOMP sessions held at once, half on each replica: how many the relay and the `artemis` balancer carry |
| `double-accept` | one staked public lobby, two acceptors at the same instant through the two replicas: one seat, one escrow kept |
| `two-games` | one player resigns two rated games on two replicas at the same instant: their `user_ratings` row must count both |
| `online-flags` | the lobby list read through each replica while the creator's only socket is on one of them: both must show the creator online, as presence is read from Redis, not from the replica's own sessions (EG-511) |
| `topic-acl` | sockets on white's replica, a guest's and white's own, try to publish the marker `eg523-marker` to the game topic and to white's own topic, and to subscribe by pattern (`/topic/#`, `/topic/**`) while white's friend request notifies black: each must be refused with an ERROR, black (on the other replica) must hear no marker and no pattern subscriber anything of black's, and the game goes on (EG-523) |
| `revoked-token` | white signs in twice, once per replica, and revokes the second session from the first: the revoked token is anonymous on HTTP, its socket on either replica is a guest's (white's own topic refused; since EG-537 also told `SESSION_REVOKED` and closed at its CONNECTED), and the live token's socket still follows it (EG-535) |
| `revoked-socket` | white signs in twice, A and B, each with a socket on both replicas that follows white's own topic; B revokes A through white's replica: A's socket there closes at once and the other within one presence sweep (`SWEEP_MS`), both told `SESSION_REVOKED`; B's sockets stay open and still hear a notification; a new socket with A's token is told and closed at its CONNECTED (EG-537) |
| `logout` | white signs in twice, A on black's replica with a socket on both replicas and B on white's; A signs out (`POST /auth/logout` with its Bearer and both tokens) through white's replica: 204; A's socket there closes at once and the other within one presence sweep, both told `SESSION_REVOKED`; on both replicas A's access token is 401, its refresh (`POST /auth/token`) is 401 and a new socket with it is refused; B's token still works and A is gone from the session list; a second sign-out is 204 too (EG-538) |
| `subscribe-snapshot` | guests open the board and its presence, one per replica, then black takes its board subscription again: each subscriber gets exactly one full frame of the board as it stands, the players (and the guests, for black's) none, and the room still sees the next move (EG-536) |

A disruption is timed off the game: `disrupt-on-mark` waits for the
`CLUSTER_MARK=disrupt` line, then runs one of `disrupt kill <1|2>` (a crash:
SIGKILL, no DISCONNECT for its sessions, then started again), `disrupt roll` (a
deploy: replica 1, then 2, each back to healthy) or `disrupt failover [<s>]`
(the Artemis primary stopped, the backup takes over, the primary back after
`<s>` seconds). `disrupt-on-mark <log> claim [<s>]` is the one that acts per
game: for each `late-move` mark it sets `timer_check_lock::<id>` for `<s>`
seconds (default 15) until k6 has finished. `disrupt-on-mark <log> stale-clock`
acts per game too: at each `stale-clock snap` mark it reads
`timers_cache::<id>`, at `restore` it sets those bytes back and `ZADD`s the game
due now (the member JSON-quoted, as the template writes it), and at `check` it
logs the index entry and the payload beside the saved game's clock:

```bash
L=/tmp/long.log; : > "$L"
scripts/e2e-cluster.sh disrupt-on-mark "$L" kill 1 &
scripts/e2e-cluster.sh k6 e2e/cluster.js -e CLUSTER_SCENARIO=long \
  -e WHITE_URL=$REPLICA_1_URL -e BLACK_URL=$REPLICA_2_URL -e RECONNECT_URL=$TRAEFIK_URL \
  -e E2E_WHITE -e E2E_BLACK -e BET=2 -e PLY_MS=800 -e HB=10000,10000 > "$L" 2>&1
scripts/e2e-cluster.sh audit "$L"
```

Give the clients a real heart-beat (`HB=10000,10000`) for anything longer than
Artemis's connection TTL: with `0,0` the relay forwards no heart-beats, nothing
else flows on a client's broker connection (moves go to `/app`), and Artemis
closes every client session after its TTL (`AMQ229014`). And keep the stale
sweep at its default when a scenario idles on purpose: a short
`GAME_STALE_ABANDON_AFTER` abandons a board that waits out a restart.

### What the broker itself allows (broker-acl)

The relay's client sessions log in to Artemis as `pc2e-client`, which the
brokers let subscribe and nothing more; its own system session keeps the system
login (EG-534). `scripts/e2e-cluster.sh broker-acl` checks that on the active
broker, past whatever the application's STOMP rules allow. It reads, through the
broker's Jolokia, which login each STOMP session holds: at most one system
session per replica, and the client sockets on the client login. So run it while
a scenario holds sockets open (`CLUSTER_SCENARIO=idle`). Then, as raw STOMP over
TCP from inside the broker's container (k6 speaks no raw TCP), it checks that:
- the client login subscribes and unsubscribes;
- the client login's SEND is refused with an ERROR;
- the system login publishes;
- a `/topic/#` subscription hears nothing.

```bash
scripts/e2e-cluster.sh k6 e2e/cluster.js -e CLUSTER_SCENARIO=idle -e WHITE_URL=$REPLICA_1_URL \
  -e BLACK_URL=$REPLICA_2_URL -e E2E_WHITE -e E2E_BLACK -e HB=10000,10000 > /tmp/idle.log 2>&1 &
sleep 20; scripts/e2e-cluster.sh broker-acl; wait
```

### Coordinating with other sessions on the host

Two JVMs plus the Artemis/ZooKeeper trio is heavy, and `earlyoom` SIGTERMs the
largest JVM when available memory dips under ~6.5 GB (swap is always full), so
the stand must not overlap a full gradle suite in another checkout. Take turns
over `SendMessage`, keep the stand down when it is not in use, and
`ollama stop <model>` + `./gradlew --stop` before bringing it up.
