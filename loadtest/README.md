# Load tests

WebSocket/STOMP load tests for the scaling work. Run them while watching the
Grafana **PC2E — Scaling** dashboard (`docker compose up` brings up Prometheus +
Grafana; see `monitoring/`). All run via Docker, no host install:

```
docker run --rm -i --network host --ulimit nofile=65535:65535 \
  -e <vars> grafana/k6 run - < loadtest/<script>.js
```

## spectators.js — read/fan-out path
Many anonymous spectators subscribe to public topics (`/topic/games/live`, and
optionally a game). No auth/DB. Vars: `VUS`, `WS_URL`, `GAME_ID`, `HOLD_S`.

```
docker run --rm -i --network host --ulimit nofile=65535:65535 -e VUS=2000 \
  grafana/k6 run - < loadtest/spectators.js
```

## players.js — authenticated write path (moves)
Each VU drives one seeded game: logs both players in, opens both sockets,
replays a fixed legal opening. **Seed first:**

```
python3 loadtest/seed_games.py 100 | docker exec -i <pg-container> psql -U postgres -d chess
docker run --rm -i --network host --ulimit nofile=65535:65535 -e GAMES=100 \
  grafana/k6 run - < loadtest/players.js
```

Vars: `GAMES`, `HTTP_URL`, `WS_URL`, `MOVE_INTERVAL_MS`, `PASSWORD`. To re-run,
reset the seed to the start position and `FLUSHALL` redis (the engine board is
cached) — the opening only replays from the initial position.

## Findings so far (single-node, local, loopback)
- **Spectators**: 2000 concurrent = clean (100% handshake, p95 ~5ms, app pools/DB
  idle). 10000 = WS connection *setup* strains (~7.5% handshake fail, p95 ~30s)
  while business logic stays flat — partly the single-host rig (k6 + app share CPU).
- **Players**: the bottleneck is the **HikariCP pool (default max 10)**. At ~100
  concurrent active games it pegs at 10 active / ~65 pending; move transactions
  queue on DB connections and per-game turn alternation desyncs. Raising the pool
  (with `nodes × pool ≤ postgres max_connections`) is the next lever.
