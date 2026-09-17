# Game frames: the recorded/synthesized frame contract

A *frame* is one message published to `/topic/game/{id}` (or its `/errors`
sibling) — the `StompGameDto` snapshot a subscriber gets, the `StompGameShortDto`
after a move, the evaluation that follows it, the terminal frame, a rematch
offer. The client's board is built from nothing else, so a sequence of frames
is the complete input of a game as the client saw it.

Three producers and one consumer share one line format:

| Producer / consumer | Where | What |
|---|---|---|
| `FrameRecorder` | back, `game` module | captures live frames from the broker channel into Redis `game:frames:{id}` |
| `FrameSequenceGenerator` | back, `game` module | synthesises the frames the server would have sent for a stored game, through the real mappers |
| `GET /admin/games/{id}/frames` | back | dumps either as `application/x-ndjson` |
| replay harness | front, `test/support/frame_*.dart` + `test/fixtures/frames/` | feeds lines through the real `StompClientChannel → GameStateFeed` and checks invariants after each |

## The line

One JSON object per line (`RecordedFrame.toJsonLine()`):

```json
{"t":1789573095480,"node":"pc2e-1","dest":"/topic/game/9je9uqI5","frame":{"id":"9je9uqI5","lm":{"s":"Qxf3+","u":"d5f3","n":18,"tm":1789573095333},"s":"PROGRESS","c":"WHITE","f":"rn2kb1r/…","rn":2,"ws":0,"bs":1}}
```

| Key | Meaning |
|---|---|
| `t` | epoch millis on the server at publication |
| `node` | `HOSTNAME` of the replica that published it; absent when unknown. Two replicas write to one list, so order is arrival order |
| `dest` | `/topic/game/{id}` or `/topic/game/{id}/errors` |
| `frame` | the payload exactly as serialised for the wire — the `@Primary` `ObjectMapper` (`NON_NULL`, no `@type`) — never re-serialised |

What a line does **not** carry, on purpose: the frame's kind (`full` when it
has `m`/`l`, `short` otherwise, `error` by destination) and its origin
(`recorded`/`synthesized`). The recorder must not parse the payload on the
publishing thread, and the origin is a property of a fixture, not of a frame —
both live in the client fixture's `<gameId>.manifest.json`.

## Synthesized sequences

`FrameSequenceGenerator` reproduces the publishers in `GameService`,
`WebSocketEventListener` and `AnalysisService`, per round:

1. a `full` snapshot of the round's start (what a SUBSCRIBE gets);
2. per move, a `short` frame — checkmate, stalemate and the automatic draws are
   *on that frame* (status, winner, reason), there is no separate terminal frame
   for them;
3. after each move a `short` evaluation frame carrying the same `lm` plus `ev`,
   when the move has one stored;
4. a separate `short` terminal frame only for resignation, agreed draw, timeout
   and disconnect;
5. between rounds, the `full` REMATCH offer and confirm frames.

What synthesis cannot know: the evaluation frame's real delay, dropped frames,
reconnects. The client harness covers those with permutations of a fixture.

The FEN of every ply is replayed by the same scalachess wrapper that wrote the
live `f`, from the round's `startFen` by UCI — so a Chess960 round starts from
the board that was actually played — and each ply is checked against the
stored move count; a sequence that does not replay is refused rather than
written with a wrong board. Clocks `wt`/`bt` are the values stored on the move
(`GameMove.whitePlayerTime/blackPlayerTime`), not the wall-clock-adjusted ones
the mapper computes for a live board.
