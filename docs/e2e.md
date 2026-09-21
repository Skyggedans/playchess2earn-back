# The e2e job: finish → rematch → round 2 → timeout

`.github/workflows/tests.yml` has two jobs. `test` runs the suite and builds
the boot jar; `e2e` boots that jar on the runner — a real Postgres and Redis
as service containers, two service accounts provisioned at boot — and plays
`e2e/rematch.js` against it with k6, over REST and raw STOMP, the way a client
plays. It runs on every push to `main` and every pull request, after `test`.

What it reaches that the suite cannot: a whole application context (there is
no `@SpringBootTest` in the repo), the WebSocket handshake, the broker, the
scheduled timer sweep, and the frames as a client actually receives them —
including their order.

## The scenario

One board between the two service accounts, a 4-second lobby clock:

| # | step | what must be true |
|---|---|---|
| 1 | snapshot on SUBSCRIBE | round 1, no moves, both clocks full, score nil-nil |
| 2–4 | e4, e5, Nf3 | `START` until black's first move, `PROGRESS` from it, the side to move |
| 5 | black resigns | `RESIGN`, white won, `cr=RESIGNATION`, `cb=<black>`, score 1–0 |
| 6 | black offers a rematch | a full frame with `ro=true`, `on=<black>`, still round 1 |
| 7 | white confirms | round 2, `START`, no moves, the start position, nothing of the last ending (`w`/`cr`/`cb`/`ro`/`on` absent), score carried, clocks full |
| 8–9 | e4, e5 | `PROGRESS` again; nobody moves after that |
| 10 | white's clock runs out | `TIMEOUT`, black won, `wt=0`, score 1–1, the frame within `CLOCK_MS + SLACK_MS` of black's move |

Then over REST: `GET /game/{id}` (round 2, `TIMEOUT`, 1–1) and
`GET /game/{id}/rounds` (two rounds: `RESIGN`/white/3 moves, `TIMEOUT`/black/2
moves).

The driver is an ordered list of steps consumed one per frame from the head:
a frame matches the head step's `when` or it is ignored. That is what makes
repeated frames harmless — the snapshot arrives once per subscribed socket,
an evaluation frame repeats a move's ply — and what keeps two sends apart.
Every step is keyed on a distinct (round, ply, status), so each fires once.

Knobs (environment): `CLOCK_MS` (4000 — one lobby clock governs both rounds:
round 1's budget between frames as much as round 2's way of ending),
`SLACK_MS` (6000 — how late the timeout frame may be; the sweep runs every
second), `TIMEOUT_MS` (90000 — the whole run).

## Reading a red run

The job prints, in order: the failing k6 check by name (`r2/timeout: the
score is 1-1`), the scenario's own lines — a stalled run says which step it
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

The CI boot, reproduced (an empty run directory matters: `spring.config.import`
loads a `./.env` from the JVM's working directory):

```bash
docker run -d --name pc2e-e2e-pg -p 55432:5432 -e POSTGRES_DB=chess \
  -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=postgres public.ecr.aws/docker/library/postgres:18-alpine
docker run -d --name pc2e-e2e-redis -p 56379:6379 public.ecr.aws/docker/library/redis:8-alpine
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

## Related

`scripts/canary.sh` plays the first half of this scenario against production
after a deploy (`docs/deploy-canary.md`); `e2e/rematch.js` and
`scripts/canary.js` carry the same STOMP helpers by hand, on purpose — a
shared module would tie the deploy gate to this file.
