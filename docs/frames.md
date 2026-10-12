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

## The invariant in production

After every frame the client compares its board (ranks and side to move) with
the frame's `f` — `CheckBoardAgainstFrameUseCase`, front repo. A disagreement is
repaired by undoing to the frame's ply and replaying its move (a full frame
from the start); what still disagrees asks the server for a fresh snapshot by
retaking the STOMP subscription. Every case is reported through the client's
diagnostics as a `REALTIME` error from source `game:frames`, the facts on the
message's second line (`round R ply N client <fen> server <fen>`) so that one
incident has one fingerprint.

The backend counts those reports on `pc2e_game_desync_total`
(`ClientErrorService`). The Grafana dashboard's "Board desyncs / 5m" panel shows
it and the Prometheus rule `GameBoardDesync` (`monitoring/alerts.yml`) fires on
`increase(pc2e_game_desync_total[5m]) > 0`. Zero is the only good number; the
reports themselves are at `GET /admin/client-errors?kind=REALTIME`.

## The frozen client

The desync check sees a board that disagrees with the server; it does not see
a board that agrees and a client that has gone silent — which is what 9je9uqI5
looked like from the server: white had ~154 s, made no move, lost on time, and
the sweep called it a timeout like any other.

The timeout sweep (`GameService.checkGameTimers`) now hands
`GameTimeoutMetrics` the facts of every loss on the clock — whose clock, how
much was on it when the deadline was armed, how long they had been silent,
whether their session was up — and `pc2e_game_timeouts_total{kind}` tells three
cases apart: `clock` (less than `GAME_TIMEOUT_FROZEN_CLOCK`, default 60 s, left:
time trouble), `frozen` (that much or more, session alive, no move: the client
froze — also a WARN line naming the game), `offline` (plenty of time, no
session: the disconnect forfeit should have settled it first, so a count here
is the two paths disagreeing). The dashboard's "Frozen clients / 5m" and
"Timeouts / 5m by kind" panels show them; the rule `GameFrozenClient` fires on
`increase(pc2e_game_timeouts_total{kind="frozen"}[5m]) > 0`. With
`GAME_DISCONNECT_ENABLED=false` no grace window is ever armed, and every
timeout with a live-looking session counts as `frozen`.

A move that arrives after the mover's flag has fallen settles the timeout
itself (EG-516, GR-CLOCK-10) and counts as `clock` whatever the last ply
left: the player was playing, a moment too late. Its INFO line reads
`Game … round …: WHITE moved 1500 ms after the flag and lost on time`. A
frame built after the flag and before the timeout carries `0` for the clock
on move, never the time stored on the last ply.

A flag against a side that cannot mate is a draw (EG-533, FIDE 6.9), whichever
path settles it: `s` = `DRAW`, `cr` = `TIMEOUT_INSUFFICIENT_MATERIAL`, no `w`
and no `cb`, and the flagged side's clock `0` — the clock that reads 0 is the
side whose flag fell. "Cannot mate" is scalachess's answer for the variant,
asked of the saved game's board: a lone king; in standard chess and Chess960
also a knight against queens only, or bishops against no knight, no pawn and
no bishop on the other colour; never in crazyhouse, King of the Hill or Racing
Kings. The flag did fall, so `pc2e_game_timeouts_total` counts it under its
kind like any other. An older client reads the unknown `cr` as none and shows
a plain draw.

## The start position on a snapshot

A full frame served on SUBSCRIBE carries `sf`, the position the round started
from (`GameRound.startFen`), next to the current `f`. A board built from the
variant alone starts where the variant says — for Chess960, a back rank of its
own — while the round is played on the one the server drew; a client joining
mid-round seeds its board from `sf` and replays `m` on it. A round at its start
is its own start (`sf` = `f`); a round from before the start was recorded has
no `sf`, and the client falls back to the variant's start, as it always did.
`FrameSequenceGenerator` writes `sf` on every full frame it synthesizes.

## The first move

In a round with a clock each side's first move is on a deadline (EG-492,
GR-CLOCK-07) — no clock runs before black's first move, so nothing else would
end a round a connected player never plays. Every frame of such a round
carries

```json
{"fmd":1790000030000,"fmw":30}
```

- `fmd` is when the first move now due must be made by, epoch millis: white's
  from the start of the round, black's from white's first move, the side to
  move's again after a takeback to fewer than two plies. An instant, not a
  remainder, because `games_cache` serves a frame long after it was built.
  Put back by the time the maintenance wall took of the window, as far as it
  is known when the frame is built (EG-505); a frame built before the wall
  still names the earlier instant, and the server never settles before the
  later one. Absent once both sides have moved, on a finished board and on a
  board without a clock.
- `fmw` is the window in seconds (`GAME_FIRST_MOVE_TIMEOUT`, default 30),
  absent when `GAME_FIRST_MOVE_ENABLED=false`.

A client counts `fmd` down only while fewer than two plies of the round are on
its board, and never from more than `fmw`, so a device clock that is off
cannot show a longer window than the server keeps. A frame that omits `fmd`
does not wipe it (GR-FRAME-06); the ply count is what ends the countdown.

Past the deadline the round ends with `cr` = `NO_FIRST_MOVE`: `s` = `CANCEL`
and `cb` naming the player who did not move, or, on an arena board, `s` =
`FORFEIT` with `w` the player who did. A player offline past the grace window
before both sides have moved ends the round the same way with `cr` =
`DISCONNECT` (GR-PRES-11). Neither window runs behind the maintenance wall:
the time it was up, and the resume grace after it, puts the deadline back
(EG-505), so a deadline missed after the wall is the player's like any other.

## Drops

Crazyhouse (EG-464). A drop goes over the move channel,
`/app/game/{id}/move`, like any move, in the shape scalachess writes it:

```json
{"t":"e3","u":"P@e3","n":5}
```

- `u` is the drop's UCI: the role in upper case whichever side drops
  (`P N B R Q`), `@`, the square. It is the one thing that makes a drop a
  drop. `d` is not read: clients have set it on every move made by dragging
  a piece. A `u` with an `@` in any other shape (`K@e4`, `p@e3`) is refused
  as `MOVE_NOT_VALID`, and so is a `t` that is not the square `u` names.
- `f` is absent, or null: a dropped piece comes from the hand.
- The rules are scalachess's — the piece in hand, an empty square, no pawn on
  the first or last rank, a check answered. What it refuses is
  `MOVE_NOT_VALID`; outside Crazyhouse every drop is.

The move row keeps `from_square` NULL, `is_drop` true, `piece` the role in
the mover's letter case (`P`/`p`), and `uci`/`san` as scalachess wrote them
(`P@e3`, `R@e8#`). Every frame that carries the drop — `lm`, a snapshot's
`m` — carries

```json
{"t":"e3","u":"P@e3","s":"P@e3","d":true,"n":5,"tm":1790000000000}
```

with no `f`, so a client that reads `f` as a square finds nothing to misread.

A crazyhouse FEN carries both hands as a ninth `/` segment, white's pieces in
upper case first — after the drop above, black holds a pawn and white nothing:

```
rnb1kbnr/ppp1pppp/8/3q4/8/4P3/PPPP1PPP/RNBQKBNR/p b KQkq - 0 3
```

The round's start is `…/RNBQKBNR/ w KQkq - 0 1`: an empty hand, and the slash
all the same. A piece that was a pawn carries `~` (`Q~`); captured, it
goes into the hand as a pawn. The client holds its hands to this segment the
way it holds its ranks to the rest of the FEN (GR-DROP-06).

`CrazyhouseDropsFixtureTest` synthesizes the client's fixture of a series with
drops — both sides dropping, a promoted queen taken back into the hand as a
pawn, a check answered by a drop, a rematch won by a mate by drop — and writes
it to `build/frames/zhDrops1.jsonl`.

## Which offer, which round

A command used to say what it was and nothing more — `{"a":"CONFIRM","i":"DRAW"}`
— so a late copy of it was refused only while the board still read "already
done". One that arrived after the board had come back round to where the
command is valid again — a fresh offer, a new round — acted on a board its
sender had never seen (EG-478). Every frame that shows an offer standing now
names it:

```json
{"on":"bob","s":"OFFER_DRAW","oid":"4f0d6c1e-8b2a-4e6f-9a51-2c7d3b8e9f10"}
```

`oid` is minted by every OFFER — a draw, a takeback, a rematch — and is absent
whenever no offer stands: an accept, a decline, a resignation, a move made over
the offer and a new round each take it away. A current client's command names
what it saw:

```json
{"a":"CONFIRM","i":"REMATCH","oid":"4f0d6c1e-8b2a-4e6f-9a51-2c7d3b8e9f10","rn":1}
{"t":"e4","u":"e2e4","n":1,"rn":2}
```

- `rn`, on every interaction and every move, is the round the board was in. A
  command for a round the board has left is refused as `ROUND_MISMATCH`
  (GR-INTER-18) before anything is written, so a resignation, an abort, a gift
  of time, an accepted rematch or a first move from the round before never
  reaches the next one. A move's `rn` is read and never framed back: a frame
  names its round once, as its own `rn`.
- `oid`, on an accept or a decline (`CONFIRM` or `CANCEL` of a draw, a
  takeback, a rematch), is the offer it answers, as the last frame named it.
  An answer naming another offer than the one standing is refused as
  `OFFER_MISMATCH` (GR-INTER-17) before anything is written, so a late decline
  never kills a fresh offer and a late accept never accepts one.
- A command that names neither — an older web build — is not checked, as a
  move without `n` is not.

What this still does not tell apart: an OFFER, or a gift of time, repeated
within one round. A repeated offer is refused while its offer stands
(`OFFER_ALREADY_SENT`) and offers again once that one has gone; a gift of time
is additive by decision (GR-CLOCK-05).

Both command payloads ignore a key they do not declare. The STOMP converter
reads them with the primary `ObjectMapper`, which is hand-built and fails on an
unknown key, and a payload that fails conversion is dropped with no error frame
— the reason a server older than `oid` and `rn` drops every command a current
client sends, and the back goes out first.
