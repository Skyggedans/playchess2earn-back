# Analysis Engine Rust

Rust/Actix HTTP wrapper around Fairy-Stockfish.

The Python implementation in `../analysis-engine` is intentionally kept as a
reference and fallback. Docker Compose uses this Rust implementation by default.

## Endpoints

- `GET /health`
- `POST /v1/evaluate`

```json
{
  "fen": "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
  "variant": "chess",
  "moveTimeMs": 150
}
```

A bot's move (EG-882) adds `"skillLevel": 0-20` (Fairy-Stockfish's `Skill
Level`, set for that search only and put back to 20 after it) and `"depth": N`
(`go depth N movetime M`, the movetime still bounding the search). Without
them the engine searches at full strength for the movetime.

## Runtime knobs

- `ENGINE_POOL_SIZE`: number of independent Fairy-Stockfish processes.
- `ENGINE_THREADS`: UCI Threads value per process.
- `ENGINE_HASH_MB`: UCI Hash value per process.
- `ENGINE_DEFAULT_MOVETIME_MS`: default analysis time if request omits it.
- `ENGINE_TIMEOUT_MS`: hard request timeout for one engine evaluation.
