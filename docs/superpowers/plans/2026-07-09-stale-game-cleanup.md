# Stale-game cleanup Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Abandon stale in-progress games and reconcile orphaned LiveKit rooms through the service layer, so `games_cache` never desyncs from the DB (no more spurious `/recording/token` 400s) and stuck egress/rooms get cleaned up.

**Architecture:** New abandon methods on `GameService` reuse its private `cleanUp()`/`saveGame()` so the cache-put and LiveKit teardown fire exactly as in a normal cancel. A separate `StaleGameCleanupService` orchestrates the batch abandon plus a LiveKit room reconciliation (kept out of `GameService`, which is intentionally decoupled from `LiveKitService` via events). Triggers: an ADMIN-only endpoint and a ShedLock-guarded scheduled job.

**Tech Stack:** Kotlin, Spring Boot, Spring Data JPA, Spring Security, ShedLock (Redis), LiveKit server SDK 0.8.0, JUnit 5 + Mockito + AssertJ.

## Global Constraints

- Reuse `GameStatus.CANCEL` for abandoned games — **no new enum value, no Flyway migration**.
- Abandon path must **not** call `moneyService.takeCommission` and must **not** settle rating.
- Each game abandoned in its **own** transaction (via the `self` proxy) so one failure can't roll back the batch.
- Admin endpoint `POST /admin/games/cleanup` requires `hasAuthority(UserRole.ADMIN.name)` — the chain's catch-all is `authorize(anyRequest, authenticated)`, so the explicit ADMIN rule is mandatory.
- Config defaults: `game.stale.abandon-after=PT24H`, `game.stale.check-rate=PT1H`, `game.stale.enabled=true`.
- Scheduled job uses `@SchedulerLock` (ShedLock), mirroring `LiveGamesService.publishLiveGames`.
- All new files under package `com.playchess2earn.chess.game`.
- Commit messages: **no `Co-Authored-By` trailer.**

---

### Task 1: `GameService.abandonStaleGame` — single-game abandon

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GameService.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/game/GameServiceAbandonTest.kt` (create)

**Interfaces:**
- Consumes: existing private `loadGame(id): Game`, private `cleanUp(game)`, public `saveGame(game): StompGameDto`, public `publishGameState(dto: StompGameDto)`, `@Lazy self: GameService`.
- Produces: `enum class AbandonOutcome { ABANDONED, SKIPPED }` (top-level in the `game` package); `fun abandonStaleGame(gameId: String): AbandonOutcome`.

- [ ] **Step 1: Write the failing test**

Create `src/test/kotlin/com/playchess2earn/chess/game/GameServiceAbandonTest.kt`:

```kotlin
package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.GameSideSelection
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.math.BigDecimal
import java.util.Optional

class GameServiceAbandonTest {

    private val cacheManager = mock(CacheManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)

    private val service = GameService(
        cacheManager = cacheManager,
        entityManager = mock(EntityManager::class.java),
        gameMapper = gameMapper,
        gameMoveMapper = mock(com.playchess2earn.chess.game.GameMoveMapper::class.java),
        gameRepository = gameRepository,
        gameRoundRepository = mock(GameRoundRepository::class.java),
        lichessMapper = mock(com.playchess2earn.chess.shared.chess.LichessMapper::class.java),
        eventPublisher = eventPublisher,
        lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
        moneyService = moneyService,
        ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
        redisTemplate = redisTemplate,
        runningGamesService = mock(RunningGamesService::class.java),
        userService = mock(com.playchess2earn.chess.user.UserService::class.java),
        lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
        self = self,
        lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
    )

    private fun lobby() = LobbyGame(
        id = "g1",
        bet = BigDecimal.ZERO,
        timeLimit = GameTimeLimit.UNLIMITED,
        variant = GameVariant.CLASSIC,
        recordable = true,
        side = GameSideSelection.RANDOM,
        creatorNickname = "alice",
        type = GameType.PUBLIC,
    )

    private fun game(status: GameStatus) = Game(
        id = "g1",
        lobby = lobby(),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.UNLIMITED,
        status = status,
    )

    @Test
    fun abandonsAnInProgressGameAsCancelWithoutCommission() {
        given(gameRepository.findById("g1")).willReturn(Optional.of(game(GameStatus.PROGRESS)))
        // cleanUp() touches these caches / redis — stub so the !! and calls don't NPE.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(self.saveGame(any())).willReturn(mock(StompGameDto::class.java))

        val outcome = service.abandonStaleGame("g1")

        assertThat(outcome).isEqualTo(AbandonOutcome.ABANDONED)

        val saved = ArgumentCaptor.forClass(Game::class.java)
        verify(self).saveGame(saved.capture())
        assertThat(saved.value.status).isEqualTo(GameStatus.CANCEL)
        verify(moneyService, never()).takeCommission(any())
    }

    @Test
    fun skipsAnAlreadyTerminalGame() {
        val terminal = mock(Game::class.java)
        given(terminal.status).willReturn(GameStatus.DRAW)
        given(gameRepository.findById("g1")).willReturn(Optional.of(terminal))

        val outcome = service.abandonStaleGame("g1")

        assertThat(outcome).isEqualTo(AbandonOutcome.SKIPPED)
        verify(self, never()).saveGame(any())
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.GameServiceAbandonTest"`
Expected: FAIL — `AbandonOutcome` / `abandonStaleGame` unresolved (compilation error).

- [ ] **Step 3: Write the minimal implementation**

In `GameService.kt`, add the enum at the top level of the file (outside the class, next to the other top-level declarations):

```kotlin
enum class AbandonOutcome { ABANDONED, SKIPPED }
```

Inside the `GameService` class body, add:

```kotlin
/**
 * Abandon a single stale in-progress game *through the service layer* so
 * games_cache, LiveKit resources and the timer deadline all stay consistent —
 * unlike a raw DB status edit, which orphans them (stale cache -> spurious
 * /recording/token 400). Idempotent: an already-terminal game is left as-is.
 * No commission (system-initiated, not a player) and no rating settlement (a
 * cancelled game has no result). On real money this is where cancelReserve
 * (refund) would go — never takeCommission.
 */
@Transactional
fun abandonStaleGame(gameId: String): AbandonOutcome {
    val game = loadGame(gameId)

    if (!game.status.isInProgress) return AbandonOutcome.SKIPPED

    cleanUp(game)

    val dto = self.saveGame(game.copy(status = GameStatus.CANCEL))
    publishGameState(dto)

    return AbandonOutcome.ABANDONED
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.GameServiceAbandonTest"`
Expected: PASS (2 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/kotlin/com/playchess2earn/chess/game/GameService.kt \
        src/test/kotlin/com/playchess2earn/chess/game/GameServiceAbandonTest.kt
git commit -m "feat(game): abandonStaleGame — cache-consistent single-game abandon"
```

---

### Task 2: batch abandon + repository query

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GameRepository.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GameService.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/game/GameServiceAbandonTest.kt` (extend)

**Interfaces:**
- Consumes: `abandonStaleGame` (Task 1), `self`, `gameRepository`.
- Produces: `GameRepository.findStaleInProgressIds(statuses: List<GameStatus>, threshold: Date): List<String>`; `data class AbandonSummary(val abandoned: Int, val skipped: Int, val failed: Int)` (top-level in `game` package); `fun abandonStaleGames(abandonAfter: Duration): AbandonSummary`.

- [ ] **Step 1: Write the failing test**

Append to `GameServiceAbandonTest.kt` (add imports `java.time.Duration`, `java.util.Date`, `org.mockito.ArgumentMatchers.eq`):

```kotlin
    @Test
    fun batchAbandonsStaleIdsAndTalliesOutcomes() {
        given(gameRepository.findStaleInProgressIds(any(), any()))
            .willReturn(listOf("a", "b", "c"))
        given(self.abandonStaleGame("a")).willReturn(AbandonOutcome.ABANDONED)
        given(self.abandonStaleGame("b")).willReturn(AbandonOutcome.SKIPPED)
        given(self.abandonStaleGame("c")).willThrow(RuntimeException("boom"))

        val summary = service.abandonStaleGames(Duration.ofHours(24))

        assertThat(summary).isEqualTo(AbandonSummary(abandoned = 1, skipped = 1, failed = 1))
    }

    @Test
    fun batchQueriesInProgressStatusesWithComputedThreshold() {
        given(gameRepository.findStaleInProgressIds(any(), any())).willReturn(emptyList())
        val before = Date.from(java.time.Instant.now().minus(Duration.ofHours(24)))

        service.abandonStaleGames(Duration.ofHours(24))

        val statuses = ArgumentCaptor.forClass(List::class.java)
        val threshold = ArgumentCaptor.forClass(Date::class.java)
        verify(gameRepository).findStaleInProgressIds(
            statuses.capture() as List<GameStatus>, threshold.capture())
        // only isInProgress statuses are queried
        assertThat(statuses.value as List<GameStatus>)
            .allMatch { (it as GameStatus).isInProgress }
        // threshold ~ now - 24h (allow a few seconds of drift)
        assertThat(threshold.value.time).isBetween(before.time - 5000, before.time + 5000)
    }
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.GameServiceAbandonTest"`
Expected: FAIL — `findStaleInProgressIds` / `abandonStaleGames` / `AbandonSummary` unresolved.

- [ ] **Step 3: Write the minimal implementation**

In `GameRepository.kt` add (import `java.util.Date`):

```kotlin
    /**
     * Ids of in-progress games (pass the isInProgress statuses) not updated since
     * [threshold] — the input to the stale-game abandon sweep.
     */
    @Query(
        """
        select g.id from Game g
        where g.status in :statuses
          and g.updatedAt < :threshold
        """
    )
    fun findStaleInProgressIds(statuses: List<GameStatus>, threshold: Date): List<String>
```

In `GameService.kt` add the top-level data class (next to `AbandonOutcome`):

```kotlin
data class AbandonSummary(val abandoned: Int, val skipped: Int, val failed: Int)
```

Add a class-level field near the top of `GameService` (mirrors `PlayerService.inProgressStatusNames`):

```kotlin
    private val inProgressStatuses = GameStatus.entries.filter { it.isInProgress }
```

Add the batch method (imports: `java.time.Duration`, `java.time.Instant`, `java.util.Date`):

```kotlin
/**
 * Abandon every in-progress game whose last update is older than [abandonAfter].
 * Not transactional itself — each game is abandoned in its own transaction via
 * the self proxy, so one failure doesn't roll back the batch.
 */
fun abandonStaleGames(abandonAfter: Duration): AbandonSummary {
    val threshold = Date.from(Instant.now().minus(abandonAfter))
    val ids = gameRepository.findStaleInProgressIds(inProgressStatuses, threshold)

    var abandoned = 0
    var skipped = 0
    var failed = 0

    ids.forEach { id ->
        try {
            when (self.abandonStaleGame(id)) {
                AbandonOutcome.ABANDONED -> abandoned++
                AbandonOutcome.SKIPPED -> skipped++
            }
        } catch (e: Exception) {
            failed++
            log.warn("Failed to abandon stale game {}: {}", id, e.message)
        }
    }

    log.info("Stale-game abandon: abandoned={}, skipped={}, failed={}", abandoned, skipped, failed)

    return AbandonSummary(abandoned, skipped, failed)
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.GameServiceAbandonTest"`
Expected: PASS (4 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/kotlin/com/playchess2earn/chess/game/GameRepository.kt \
        src/main/kotlin/com/playchess2earn/chess/game/GameService.kt \
        src/test/kotlin/com/playchess2earn/chess/game/GameServiceAbandonTest.kt
git commit -m "feat(game): abandonStaleGames batch + findStaleInProgressIds query"
```

---

### Task 3: `LiveKitService.listActiveRoomNames`

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/LiveKitService.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/livekit/LiveKitServiceRoomsTest.kt` (create)

**Interfaces:**
- Consumes: existing private `executeWithRetry(label, call)`, `roomServiceClient: RoomServiceClient`.
- Produces: `fun listActiveRoomNames(): List<String>`.

- [ ] **Step 1: Write the failing test**

Create `src/test/kotlin/com/playchess2earn/chess/livekit/LiveKitServiceRoomsTest.kt`:

```kotlin
package com.playchess2earn.chess.livekit

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.storage.S3Properties
import io.livekit.server.EgressServiceClient
import io.livekit.server.RoomServiceClient
import livekit.LivekitModels.Room
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import retrofit2.Call
import retrofit2.Response

class LiveKitServiceRoomsTest {

    private val roomServiceClient = mock(RoomServiceClient::class.java)

    private val service = LiveKitService(
        liveKitProps = LiveKitProperties(url = "u", key = "k", secret = "s"),
        s3Props = mock(S3Properties::class.java),
        roomServiceClient = roomServiceClient,
        egressServiceClient = mock(EgressServiceClient::class.java),
        gameRepository = mock(GameRepository::class.java),
        objectMapper = ObjectMapper(),
    )

    @Test
    fun returnsNamesOfActiveRooms() {
        val rooms = listOf(
            Room.newBuilder().setName("g1").build(),
            Room.newBuilder().setName("g2").build(),
        )
        @Suppress("UNCHECKED_CAST")
        val call = mock(Call::class.java) as Call<List<Room>>
        given(call.execute()).willReturn(Response.success(rooms))
        given(roomServiceClient.listRooms(any())).willReturn(call)

        assertThat(service.listActiveRoomNames()).containsExactly("g1", "g2")
    }
}
```

> Note: confirm `LiveKitService`'s constructor parameter order/names against the current file when wiring the mocks; adjust the `mock(...)` args to match.

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.playchess2earn.chess.livekit.LiveKitServiceRoomsTest"`
Expected: FAIL — `listActiveRoomNames` unresolved.

- [ ] **Step 3: Write the minimal implementation**

In `LiveKitService.kt` add (the SDK `RoomServiceClient.listRooms(names: List<String>)` returns `Call<List<Room>>`; empty list = all rooms):

```kotlin
/** Names (== game ids) of every currently-live LiveKit room. */
fun listActiveRoomNames(): List<String> =
    executeWithRetry("listRooms") { roomServiceClient.listRooms(emptyList()) }
        .map { it.name }
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "com.playchess2earn.chess.livekit.LiveKitServiceRoomsTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/kotlin/com/playchess2earn/chess/livekit/LiveKitService.kt \
        src/test/kotlin/com/playchess2earn/chess/livekit/LiveKitServiceRoomsTest.kt
git commit -m "feat(livekit): listActiveRoomNames"
```

---

### Task 4: config properties + registration

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/game/StaleGameProperties.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/ChessApplication.kt`
- Modify: `src/main/resources/application.yml`

**Interfaces:**
- Produces: `StaleGameProperties(abandonAfter: Duration, checkRate: Duration, enabled: Boolean)` bean, prefix `game.stale`.

- [ ] **Step 1: Create the properties class**

Create `src/main/kotlin/com/playchess2earn/chess/game/StaleGameProperties.kt`:

```kotlin
package com.playchess2earn.chess.game

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "game.stale")
data class StaleGameProperties(
    /** Idle age (by updatedAt) before an in-progress game is abandoned. */
    val abandonAfter: Duration = Duration.ofHours(24),
    /** How often the scheduled cleanup runs. */
    val checkRate: Duration = Duration.ofHours(1),
    /** Master switch for the scheduled cleanup job. */
    val enabled: Boolean = true,
)
```

- [ ] **Step 2: Register the properties bean**

In `ChessApplication.kt`, add `StaleGameProperties::class` to the existing `@EnableConfigurationProperties(...)` list (import `com.playchess2earn.chess.game.StaleGameProperties`).

- [ ] **Step 3: Add explicit defaults to `application.yml`**

Under a top-level `game:` key (create it if absent) in `src/main/resources/application.yml`:

```yaml
game:
  stale:
    abandon-after: PT24H
    check-rate: PT1H
    enabled: true
```

- [ ] **Step 4: Verify it compiles and the context loads**

Run: `./gradlew compileKotlin`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add src/main/kotlin/com/playchess2earn/chess/game/StaleGameProperties.kt \
        src/main/kotlin/com/playchess2earn/chess/ChessApplication.kt \
        src/main/resources/application.yml
git commit -m "feat(game): StaleGameProperties config (abandon-after, check-rate, enabled)"
```

---

### Task 5: `StaleGameCleanupService` — reconcile + orchestrate

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/game/StaleGameCleanupService.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/game/StaleGameCleanupServiceTest.kt` (create)

**Interfaces:**
- Consumes: `GameService.abandonStaleGames(Duration): AbandonSummary`, `GameService` (no direct LiveKit dep — GameService stays decoupled), `LiveKitService.listActiveRoomNames()`, `LiveKitService.stopRecordingForGame(id)`, `LiveKitService.deleteGameRoom(id)`, `GameRepository.findById`, `StaleGameProperties`.
- Produces: `data class ReconcileSummary(val roomsReconciled: Int, val roomsFailed: Int)`; `data class CleanupResult(val abandon: AbandonSummary, val reconcile: ReconcileSummary)`; `fun reconcileLiveKitRooms(): ReconcileSummary`; `fun cleanup(): CleanupResult`.

- [ ] **Step 1: Write the failing test**

Create `src/test/kotlin/com/playchess2earn/chess/game/StaleGameCleanupServiceTest.kt`:

```kotlin
package com.playchess2earn.chess.game

import com.playchess2earn.chess.livekit.LiveKitService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Duration
import java.util.Optional

class StaleGameCleanupServiceTest {

    private val gameService = mock(GameService::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val liveKitService = mock(LiveKitService::class.java)
    private val props = StaleGameProperties()

    private val service = StaleGameCleanupService(gameService, gameRepository, liveKitService, props)

    private fun gameWith(status: GameStatus): Game =
        mock(Game::class.java).also { given(it.status).willReturn(status) }

    @Test
    fun reconcilesRoomsOfTerminalGamesButLeavesLiveOnesAlone() {
        given(liveKitService.listActiveRoomNames()).willReturn(listOf("dead", "live", "gone"))
        given(gameRepository.findById("dead")).willReturn(Optional.of(gameWith(GameStatus.CANCEL)))
        given(gameRepository.findById("live")).willReturn(Optional.of(gameWith(GameStatus.PROGRESS)))
        given(gameRepository.findById("gone")).willReturn(Optional.empty())

        val summary = service.reconcileLiveKitRooms()

        assertThat(summary).isEqualTo(ReconcileSummary(roomsReconciled = 2, roomsFailed = 0))
        verify(liveKitService).stopRecordingForGame("dead")
        verify(liveKitService).deleteGameRoom("dead")
        verify(liveKitService).stopRecordingForGame("gone")
        verify(liveKitService).deleteGameRoom("gone")
        verify(liveKitService, never()).deleteGameRoom("live")
    }

    @Test
    fun cleanupDelegatesToAbandonAndReconcile() {
        given(gameService.abandonStaleGames(Duration.ofHours(24)))
            .willReturn(AbandonSummary(2, 0, 0))
        given(liveKitService.listActiveRoomNames()).willReturn(emptyList())

        val result = service.cleanup()

        assertThat(result.abandon).isEqualTo(AbandonSummary(2, 0, 0))
        assertThat(result.reconcile).isEqualTo(ReconcileSummary(0, 0))
        verify(gameService).abandonStaleGames(Duration.ofHours(24))
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.StaleGameCleanupServiceTest"`
Expected: FAIL — `StaleGameCleanupService` unresolved.

- [ ] **Step 3: Write the minimal implementation**

Create `src/main/kotlin/com/playchess2earn/chess/game/StaleGameCleanupService.kt`:

```kotlin
package com.playchess2earn.chess.game

import com.playchess2earn.chess.livekit.LiveKitService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

data class ReconcileSummary(val roomsReconciled: Int, val roomsFailed: Int)

data class CleanupResult(val abandon: AbandonSummary, val reconcile: ReconcileSummary)

/**
 * Orchestrates stale-game cleanup. Kept separate from GameService because the
 * reconcile step depends on LiveKitService, and GameService is deliberately
 * decoupled from it (LiveKit calls go through after-commit events).
 */
@Service
class StaleGameCleanupService(
    private val gameService: GameService,
    private val gameRepository: GameRepository,
    private val liveKitService: LiveKitService,
    private val props: StaleGameProperties,
) {
    private val log = LoggerFactory.getLogger(StaleGameCleanupService::class.java)

    /** Abandon stale in-progress games, then reconcile orphaned LiveKit rooms. */
    fun cleanup(): CleanupResult {
        val abandon = gameService.abandonStaleGames(props.abandonAfter)
        val reconcile = reconcileLiveKitRooms()

        return CleanupResult(abandon, reconcile)
    }

    /**
     * Stop egress and delete LiveKit rooms whose game is already terminal in the
     * DB (or absent) — cleans up resources orphaned by out-of-band status edits.
     * Only touches rooms that are actually live; never changes DB status.
     */
    fun reconcileLiveKitRooms(): ReconcileSummary {
        var reconciled = 0
        var failed = 0

        liveKitService.listActiveRoomNames().forEach { roomName ->
            val game = gameRepository.findById(roomName).orElse(null)

            if (game != null && game.status.isInProgress) return@forEach

            try {
                liveKitService.stopRecordingForGame(roomName)
                liveKitService.deleteGameRoom(roomName)
                reconciled++
            } catch (e: Exception) {
                failed++
                log.warn("Failed to reconcile LiveKit room {}: {}", roomName, e.message)
            }
        }

        log.info("LiveKit reconcile: reconciled={}, failed={}", reconciled, failed)

        return ReconcileSummary(reconciled, failed)
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.StaleGameCleanupServiceTest"`
Expected: PASS (2 tests).

- [ ] **Step 5: Commit**

```bash
git add src/main/kotlin/com/playchess2earn/chess/game/StaleGameCleanupService.kt \
        src/test/kotlin/com/playchess2earn/chess/game/StaleGameCleanupServiceTest.kt
git commit -m "feat(game): StaleGameCleanupService — LiveKit reconcile + cleanup orchestration"
```

---

### Task 6: admin endpoint + security rule

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/game/AdminGameController.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/shared/security/WebSecurityConfig.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/game/AdminGameControllerTest.kt` (create)

**Interfaces:**
- Consumes: `StaleGameCleanupService.cleanup(): CleanupResult`.
- Produces: `POST /admin/games/cleanup` returning `CleanupResult`.

- [ ] **Step 1: Write the failing test**

Create `src/test/kotlin/com/playchess2earn/chess/game/AdminGameControllerTest.kt`:

```kotlin
package com.playchess2earn.chess.game

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

class AdminGameControllerTest {

    private val cleanupService = mock(StaleGameCleanupService::class.java)
    private val controller = AdminGameController(cleanupService)

    @Test
    fun cleanupReturnsTheServiceResult() {
        val result = CleanupResult(AbandonSummary(3, 1, 0), ReconcileSummary(2, 0))
        given(cleanupService.cleanup()).willReturn(result)

        assertThat(controller.cleanup()).isEqualTo(result)
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.AdminGameControllerTest"`
Expected: FAIL — `AdminGameController` unresolved.

- [ ] **Step 3: Write the controller**

Create `src/main/kotlin/com/playchess2earn/chess/game/AdminGameController.kt`:

```kotlin
package com.playchess2earn.chess.game

import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/admin/games")
class AdminGameController(
    private val cleanupService: StaleGameCleanupService,
) {
    /** Abandon stale in-progress games and reconcile orphaned LiveKit rooms. ADMIN-only. */
    @PostMapping("/cleanup")
    fun cleanup(): CleanupResult = cleanupService.cleanup()
}
```

- [ ] **Step 4: Add the ADMIN security rule**

In `WebSecurityConfig.kt`, inside `authorizeHttpRequests { ... }`, immediately before the `authorize(anyRequest, authenticated)` line, add (mirrors the existing `PUT /complaint` rule; `HttpMethod` and `UserRole` are already imported):

```kotlin
authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/admin/games/cleanup"), hasAuthority(UserRole.ADMIN.name))
```

- [ ] **Step 5: Run the test + full build to verify it passes**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.AdminGameControllerTest"`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add src/main/kotlin/com/playchess2earn/chess/game/AdminGameController.kt \
        src/main/kotlin/com/playchess2earn/chess/shared/security/WebSecurityConfig.kt \
        src/test/kotlin/com/playchess2earn/chess/game/AdminGameControllerTest.kt
git commit -m "feat(game): ADMIN POST /admin/games/cleanup endpoint"
```

---

### Task 7: scheduled job

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/game/StaleGameSchedule.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/game/StaleGameScheduleTest.kt` (create)

**Interfaces:**
- Consumes: `StaleGameCleanupService.cleanup()`, `StaleGameProperties.enabled`.
- Produces: `StaleGameSchedule.runScheduledCleanup()`.

- [ ] **Step 1: Write the failing test**

Create `src/test/kotlin/com/playchess2earn/chess/game/StaleGameScheduleTest.kt`:

```kotlin
package com.playchess2earn.chess.game

import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class StaleGameScheduleTest {

    private val cleanupService = mock(StaleGameCleanupService::class.java)

    private fun schedule(enabled: Boolean) =
        StaleGameSchedule(cleanupService, StaleGameProperties(enabled = enabled))

    @Test
    fun runsCleanupWhenEnabled() {
        given(cleanupService.cleanup()).willReturn(CleanupResult(AbandonSummary(0, 0, 0), ReconcileSummary(0, 0)))

        schedule(enabled = true).runScheduledCleanup()

        verify(cleanupService).cleanup()
    }

    @Test
    fun skipsCleanupWhenDisabled() {
        schedule(enabled = false).runScheduledCleanup()

        verify(cleanupService, never()).cleanup()
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.StaleGameScheduleTest"`
Expected: FAIL — `StaleGameSchedule` unresolved.

- [ ] **Step 3: Write the scheduled component**

Create `src/main/kotlin/com/playchess2earn/chess/game/StaleGameSchedule.kt`:

```kotlin
package com.playchess2earn.chess.game

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Periodically abandons stale in-progress games and reconciles orphaned LiveKit
 * rooms. ShedLock so it runs once per interval cluster-wide, not once per node.
 */
@Component
class StaleGameSchedule(
    private val cleanupService: StaleGameCleanupService,
    private val props: StaleGameProperties,
) {
    @Scheduled(fixedRateString = "\${game.stale.check-rate:PT1H}")
    @SchedulerLock(name = "staleGameCleanup", lockAtLeastFor = "PT30S", lockAtMostFor = "PT10M")
    fun runScheduledCleanup() {
        if (!props.enabled) return

        cleanupService.cleanup()
    }
}
```

- [ ] **Step 4: Run the test + full suite to verify it passes**

Run: `./gradlew test --tests "com.playchess2earn.chess.game.StaleGameScheduleTest"`
Expected: PASS (2 tests).

Then the full suite:

Run: `./gradlew test`
Expected: BUILD SUCCESSFUL (all pre-existing tests still green).

- [ ] **Step 5: Commit**

```bash
git add src/main/kotlin/com/playchess2earn/chess/game/StaleGameSchedule.kt \
        src/test/kotlin/com/playchess2earn/chess/game/StaleGameScheduleTest.kt
git commit -m "feat(game): scheduled stale-game cleanup (ShedLock)"
```

---

## One-time pass (post-deploy)

After deploying, run the cleanup once as an ADMIN user:

```bash
curl -sk -X POST -H "Authorization: Bearer <ADMIN_JWT>" \
  "https://localdev.playchess2earn.com:8443/admin/games/cleanup"
```

Expected JSON: `{"abandon":{"abandoned":N,...},"reconcile":{"roomsReconciled":M,...}}`.
This abandons any currently-stuck in-progress games and reconciles orphaned
LiveKit rooms/egress (e.g. `VxAFaE0c` round 2 stuck `RECORDING`). The already-
evicted `games_cache` entries stay consistent going forward; the scheduled job
prevents recurrence.

## Verification checklist

- After the one-time pass: for a previously-stuck game, `GET /game/{id}` (cached
  snapshot) reports a terminal status matching the DB; opening it in the app no
  longer fires `/recording/token` (or, if it does during a transition, it's the
  correct 400 that the client swallows).
- `./gradlew test` fully green.
