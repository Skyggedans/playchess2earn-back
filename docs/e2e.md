# The e2e job: finish → rematch → round 2 → timeout → round 3 → no first move

`.github/workflows/tests.yml` has two jobs. `test` runs the suite and builds
the boot jar; `e2e` boots that jar on the runner — a real Postgres and Redis
as service containers, two service accounts provisioned at boot — and plays
`e2e/rematch.js` against it with k6, over REST and raw STOMP, the way a client
plays, then a whole real game (`e2e/long-game.js`, below). It runs on every
push to `main` and every pull request, after `test`.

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
stack is kept), `down` kills the JVM it started and removes both containers.

| variable | default | |
|---|---|---|
| `E2E_HTTP_PORT` / `E2E_PG_PORT` / `E2E_REDIS_PORT` | 18080 / 15432 / 16379 | |
| `E2E_STATE_DIR` | `/tmp/pc2e-e2e` | `app.pid`, `app.log`, `run/` (the JVM's working directory) |
| `E2E_CONTAINERS` | 1 | 0: use whatever listens on the two ports (Actions service containers) |
| `E2E_READY_TIMEOUT` | 180 | seconds |
| `JAR` | the one `build/libs/playchess2earn-back-*-SNAPSHOT.jar` that is not `-plain` | |
| `CORS_SUBDOMAINS` | `http://localhost:18090` | where `patrol test --web-port 18090` serves the app |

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
| `PSQL` | `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA` (in Actions: `psql -h localhost -U postgres -d chess -tA` with `PGPASSWORD`) |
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
| `E2E_SCENARIO` | `first-game` | `first-game`, `rematch`, `takeback` or `crazyhouse` |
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
has no deposit chain and no `dev` profile (`/dev/wallet/credit`), so it writes
what that endpoint would — the balance row and one `ADJUSTMENT` ledger row
referenced `E2eSeed`, ids from Hibernate's pooled `<table>_seq` sequences. It
refuses a database with more than ten users. `scripts/e2e-stack.sh` passes
`E2E_MONEY_ENFORCE` (default `false`) through as `MONEY_ENFORCE`.

## Related

`scripts/canary.sh` plays the first half of this scenario against production
after a deploy (`docs/deploy-canary.md`); `e2e/rematch.js`, `e2e/long-game.js`
and `scripts/canary.js` carry the same STOMP helpers by hand, on purpose — a
shared module would tie the deploy gate to these files.
