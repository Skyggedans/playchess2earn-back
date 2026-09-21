# The deploy canary

After `docker compose up -d` and readiness, `scripts/deploy.sh` plays one
scripted game on the new build before it lowers the maintenance wall (or, when
there is no wall, before it declares the deploy done): two service accounts,
a private challenge, three moves and a resignation over STOMP, the frames
back, the finished game on REST. If any step does not happen the images are
rolled back to the tag the deploy kept (`scripts/deploy.sh --rollback <tag>`,
re-executed from the deploy itself), and the wall — if one was up — comes down
only after that.

`verify_release` still runs at the end; it checks that the right build answers
`GET /`. The canary checks that the build can be played.

## What it exercises

| Step | Door | Would have caught |
|---|---|---|
| `POST /auth/login` ×2 | JWT, users table, security chain | a broken filter chain, a migration that lost the users |
| `GET /user/@me` | authenticated REST | JWT ↔ user lookup |
| `POST /lobby` (CHALLENGE, bet 0), `PUT /lobby/{id}/accept` | lobby → game creation, the `games` write path, `@Version` | any of the 2026-09-16 rematch/score regressions on creation |
| two `wss://…/ws/websocket?token=` sessions, SUBSCRIBE `/topic/game/{id}` | STOMP handshake, the broker relay to Artemis, the snapshot on SUBSCRIBE | relay down, wrong CORS origins, a frame the mapper cannot serialise |
| three `SEND /app/game/{id}/move` | `GameService.move`, scalachess, timers, the broadcast | 9je9uqI5's class: the board that stops accepting moves |
| `SEND …/interaction {OFFER, RESIGN}` | the interaction path, the terminal frame | a resignation that does not end the game |
| `GET /game/{id}` | the finished row: `RESIGN`, three plies, WHITE won | a result that is published but not stored |

Not exercised: money (bet 0 by rule), rating (casual), LiveKit, the web app.

## The accounts

`SERVICE_ACCOUNTS=email:password,email:password` in the host `.env`. The
backend provisions them at boot (`ServiceAccountProvisioner`): confirmed,
enabled, onboarded, roles `USER` + `SERVICE`, nickname = the e-mail's local
part; rotating a password in the variable rotates it in the database on the
next boot. Passwords: 16+ random characters, no commas (the first colon of an
entry is the separator).

What `SERVICE` means:

- they are **not on any public list** — live feed and board count, players
  catalog and total, presence ticker, profile sitemap;
- they **play only each other**, unstaked, by private challenge; the lobby and
  the matchmaking queue refuse anything else (`400 Service accounts play only
  each other`);
- they **act behind the maintenance wall** (HTTP and STOMP), which is what lets
  the canary run before real players are let back in. Nobody logs in behind
  the wall, so `deploy.sh` takes their tokens *before* raising it.

Their games are real rows in `games`/`moves`/`lobby` — the record of every
deploy's canary, readable by id like any game.

## Running it by hand

```bash
scripts/canary.sh                              # against https://$API_DOMAIN from .env
scripts/canary.sh --base http://localhost:8080 # a local stack
SERVICE_ACCOUNTS='a@x:pw,b@x:pw' scripts/canary.sh --base …   # credentials from the environment
```

It runs `scripts/canary.js` in `grafana/k6` (Docker, `--network host`); exit 0
when every check passed, 99 when one did not (k6's threshold exit), 2 when
there are no credentials. A failure prints the step that failed and, for a
stalled game, the last frame seen (`sockets connected`, `hm`, `s`). A run that
fails mid-game tries to abort or resign the board it leaves behind.

## Reading a failed deploy

```
==> Canary: play a game on the new build (behind the wall, if one is up)
canary: https://api.playchess2earn.com
    ✗ PUT /lobby/{id}/accept
WARN: the canary game failed on 2ca27cd — rolling back to 55ed141
==> Rollback to image tag 55ed141
```

The deploy then behaves exactly like `scripts/deploy.sh --rollback 55ed141`
(plus `--maintenance` if the wall was up): retag, `up -d --no-build`, wait,
play the canary once more on the old build for information, lower the wall,
`verify_release`. Migrations the new build applied stay applied (Flyway
ignores versions ahead of the running code).

Skipping it: `scripts/deploy.sh --no-canary`. Without `SERVICE_ACCOUNTS` in
`.env`, or when the accounts cannot log in on the *running* build (their first
deploy), the canary is skipped with a warning rather than failing the deploy.

## First time on a host

1. Generate two passwords, add `SERVICE_ACCOUNTS=…` to the host `.env`.
2. Deploy as usual — this deploy skips the canary (the accounts do not exist on
   the running build yet) and the new build provisions them at boot; check the
   log line `Provisioned service account canary-white (…)`.
3. `scripts/canary.sh` by hand once — green means the next deploy is covered.

## After the deploy: what the new build changed in the data

Every boot-time repair (backfills, the service-account provisioning, the puzzle
import) journals its run in `backfill_runs` — `GET /admin/backfills` as ADMIN,
or the SQL in `docs/backfills.md`. A deploy that ships a changed repair is
worth a look before it writes: `BACKFILL_MODE=DRY_RUN` on the first replica, or
`POST /admin/backfills/<name>/dry-run` on the running one, then `APPLY`.
