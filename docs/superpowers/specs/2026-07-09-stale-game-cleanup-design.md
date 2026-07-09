# Stale-game cleanup — design

Date: 2026-07-09
Status: Approved (pending spec review)
Repo: playchess2earn-back

## Problem

Games whose status is changed **out-of-band** (e.g. manual SQL cancelling stuck
games) leave orphaned state that the normal game lifecycle would have cleaned up:

- **Stale `games_cache`.** `GameService.getGame` is `@Cacheable("games_cache")`; the
  STOMP snapshot (`publishGameState` → `self.getGame`) and REST `GET /game/{id}`
  both serve this cache. When a game is cancelled directly in the DB, the cache
  still holds the last live status (e.g. `OFFER_DRAW`/`START` = in-progress). The
  frontend maps that to a joinable status and requests a LiveKit video token; the
  token endpoint (`LiveKitService.createToken`) reads the **fresh DB** (`CANCEL`)
  and returns `400 "…not in progress (status=CANCEL)"`. Observed on `VxAFaE0c`.
- **Orphaned LiveKit resources.** No `StopRecordingEvent`/`DeleteLiveKitRoomEvent`
  fire, so egress can hang in `RECORDING` and rooms leak. Observed on `VxAFaE0c`
  round 2 (stuck `RECORDING`, rounds 3–4 `FAILED`).
- **Orphaned timer deadlines** in the Redis ZSET index — the scheduler keeps
  trying to time out a game that is already over.

Normal in-app transitions do **not** cause this: every transition (cancel, resign,
draw, timeout, finish, rematch) runs through `self.saveGame`, which is
`@CachePut("games_cache")`, and cancellations run `cleanUp()`. So the desync is a
consequence of bypassing the service layer, not a production code bug in the happy
path. This feature makes stuck-game cleanup safe by routing it **through** the
service, and adds a one-time reconciliation for LiveKit resources already orphaned.

## Goals

- Abandon stale in-progress games through the service layer so the cache, LiveKit
  resources and timer deadlines stay consistent — no more stale-cache `400`s.
- Reconcile already-terminal games that still have live LiveKit egress/rooms.
- Trigger both from an admin endpoint (manual/one-time) and a scheduled job (auto).

## Non-goals

- No money logic. `MoneyService` is entirely stubbed (all TODO no-ops); the abandon
  path deliberately does **not** call `takeCommission` (system-initiated, not a
  player). A forward-looking comment notes that on real money the abandon path
  should `cancelReserve` (refund), not `takeCommission`.
- No new `GameStatus` value — reuse `CANCEL`, so **no Flyway migration** for the
  enum CHECK constraint is needed.
- `WAITING_FOR_OPPONENT` games are out of scope (not `isInProgress`; open challenges
  have their own lobby lifecycle).
- No rating settlement on abandon (a cancelled game has no result).

## Design

Approach: a dedicated abandon path in `GameService`, reusing the existing
`cleanUp()` and `saveGame()` helpers — **not** overloading `cancelGame` (which
guards status to `START`/`REVERT_MOVE` and takes commission).

### 1. `GameService.abandonStaleGame(gameId): AbandonResult` `@Transactional`

```
val game = loadGame(gameId)
if (!game.status.isInProgress) return SKIPPED            // idempotent
cleanUp(game)                                            // StopRecording + DeleteRoom (AFTER_COMMIT) + evict timers/lichess + timer-deadline
val dto = self.saveGame(game.copy(status = CANCEL))      // persist CANCEL + @CachePut(games_cache)
publishGameState(dto)                                    // STOMP: live clients see the game end
return ABANDONED
```

- No `takeCommission`, no `settleRating`.
- `saveGame` already recomputes `durationMs` for terminal games and calls
  `syncCurrentRound` — desired.
- `cleanUp`'s events are `@TransactionalEventListener(AFTER_COMMIT, fallbackExecution=true)`,
  so LiveKit teardown fires after this transaction commits, from any context.

### 2. Stale selection — repository + orchestration

- `GameRepository.findStaleInProgressIds(threshold: Instant): List<String>` — JPQL:
  `status IN (START, PROGRESS, OFFER_DRAW, OFFER_REVERT_MOVE, REVERT_MOVE)
   AND updatedAt < :threshold`. (These are exactly the `isInProgress=true`
  statuses.)
- `GameService.abandonStaleGames(abandonAfter: Duration): CleanupSummary` — computes
  `threshold = now - abandonAfter`, iterates ids, calls `self.abandonStaleGame(id)`
  each in its **own** transaction (so one failure doesn't roll back the batch),
  catches/logs per-game failures. Returns `{abandoned, skipped, failed}`.

### 3. `GameService.reconcileLiveKitRooms(): ReconcileSummary`

- List active LiveKit rooms (`roomServiceClient.listRooms()`; add a thin
  `LiveKitService.listRoomNames()` wrapper). For each room whose gameId is
  **terminal in the DB** (or has no game) → `liveKitService.stopRecordingForGame(id)`
  then `liveKitService.deleteGameRoom(id)` (both idempotent, best-effort, already
  exist). Does not touch DB status. Returns `{roomsReconciled, failed}`.
- Room-listing (not per-terminal-game iteration) keeps it O(live rooms), not O(all
  finished games).

### 4. Triggers

- **Admin endpoint:** `POST /admin/games/cleanup` → runs `abandonStaleGames(configured)`
  + `reconcileLiveKitRooms()`, returns a combined JSON summary. This is also the
  one-time pass. Secured by adding
  `authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/admin/games/cleanup"), hasAuthority(UserRole.ADMIN.name))`
  in `WebSecurityConfig` (mirrors the existing `/complaint` admin rule).
- **Scheduled job:** a new `@Component` with
  `@Scheduled(fixedRateString = "\${game.stale.check-rate:PT1H}") @SchedulerLock(name = "abandonStaleGames", …)`
  (ShedLock, mirrors `LiveGamesService`) → same two calls; guarded by
  `game.stale.enabled`.

### 5. Config (`@ConfigurationProperties("game.stale")` + `application.yml`)

| Property | Default | Meaning |
|---|---|---|
| `game.stale.abandon-after` | `PT24H` | idle age (by `updatedAt`) before an in-progress game is abandoned |
| `game.stale.check-rate` | `PT1H` | scheduled-job period |
| `game.stale.enabled` | `true` | scheduled-job on/off |

24h rationale: LIMITED games time out via the existing timer job, so they never sit
stale; an UNLIMITED game with no move for 24h is effectively abandoned (both players
gone).

## Security

`/admin/games/cleanup` requires `ADMIN` authority (`UserRole.ADMIN`). The chain's
catch-all is `authorize(anyRequest, authenticated)` — i.e. any logged-in `USER`
would otherwise reach it — so an explicit ADMIN rule is **mandatory**. Add
`authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/admin/games/cleanup"), hasAuthority(UserRole.ADMIN.name))`
to `WebSecurityConfig`, before the `anyRequest` line (mirrors the existing
`PUT /complaint` admin rule).

## Testing (per-task)

- `abandonStaleGame`: in-progress → `CANCEL`; `@CachePut` refreshes `games_cache`
  (assert cache value / that `getGame` returns CANCEL); idempotent no-op on an
  already-terminal game; `takeCommission` never invoked (mock verify).
- `GameRepository.findStaleInProgressIds` (`@DataJpaTest`): returns only in-progress
  games older than the threshold; excludes terminal and recent ones.
- `reconcileLiveKitRooms`: a room for a terminal game is stopped + deleted; a room
  for a live game is left alone (mock `roomServiceClient`/`egressServiceClient`).
- `abandonStaleGames`: per-game failure is isolated (one throw doesn't abort the
  batch); summary counts correct.

## Rollout / one-time pass

After deploy, call `POST /admin/games/cleanup` once (as ADMIN) to abandon the
currently-stuck in-progress games and reconcile orphaned LiveKit rooms/egress
(e.g. `VxAFaE0c` round 2). The stale `games_cache` entries for already-cancelled
games were already evicted manually during diagnosis; the endpoint keeps them
consistent going forward and the scheduled job prevents recurrence.

## Risks / mitigations

- **Over-aggressive abandon** of a legitimately-slow UNLIMITED game → 24h threshold
  is configurable and conservative; job can be disabled via `game.stale.enabled`.
- **LiveKit API errors** during reconcile → best-effort, per-room try/catch, logged;
  LiveKit's own `emptyTimeout` GC is the backstop.
- **Multi-node double-run** of the scheduled job → ShedLock (`@SchedulerLock`).
