package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.SettlementSummary
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Optional

/**
 * The maintenance wall stops the clocks (EG-505, owner decisions of 2026-10-04).
 *
 * Behind the wall nobody can move: the interceptor refuses every SEND. Nothing
 * paused a clock, though, so on the EG-503 stand a staked game whose player to
 * move had 20 s left was settled TIMEOUT 20.7 s after the wall went up, with
 * the stake and both ratings moved while nobody could play. Every clock now
 * leaves out the time the platform was down, as the recorded windows tell it
 * ([MaintenanceStatePort.downtimeBetween]): the sweep settles nothing until the
 * time left at the wall has run out after it, and the next move is not charged
 * for the wall.
 */
class GameServiceMaintenanceWallTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val cache = mock(Cache::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val userService = mock(UserService::class.java)
    private val maintenanceState = mock(MaintenanceStatePort::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val values = mock(ValueOperations::class.java) as ValueOperations<String, Any>
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)
    private val clockIndex = mock(GameClockIndex::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = gamePresenceService,
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = maintenanceState,
            ratingService = ratingService,
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = userService,
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = self,
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = mock(ReputationPort::class.java),
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
            clockIndex = clockIndex,
        )

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    @BeforeEach
    fun stubInfrastructure() {
        given(cacheManager.getCache(anyString())).willReturn(cache)
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(redisTemplate.opsForValue()).willReturn(values)
        given(values.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(true)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(StompGameShortDto(id = GAME))
        given(ratingService.settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString()))
            .willReturn(RatingService.Settlement(whiteDelta = -8, blackDelta = 8, whiteAfter = 1492, blackAfter = 1508))
        given(moneyService.settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), nn(any())))
            .willReturn(SettlementSummary(stake = BigDecimal("10"), rake = BigDecimal("0.50"), settled = true))
    }

    // ---- the sweep ----------------------------------------------------------------

    @Test
    @GameRule("GR-CLOCK-09")
    fun `behind the wall a flag that has fallen settles nothing, and the sweep comes back when the time would be up`() {
        // White's clock started 30 s ago with 20 s on it, so by the clock alone
        // the flag fell 10 s ago -- but the wall has been up for the last 25 s.
        val now = System.currentTimeMillis()
        val lastMoveAt = now - 30_000
        val expiration = lastMoveAt + 20_000

        dueTimer(lastMoveAt, expiration)
        wallFor(Duration.ofSeconds(25))

        service.checkGameTimers(GAME)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(moneyService, ratingService)
        // The 5 s white had left when the wall went up still stand: the sweep
        // comes back when they would run out. The deadline itself stays as the
        // saved game has it (EG-518), the wall left out of it.
        verify(clockIndex).arm(GAME, 0L, GameSide.WHITE, expiration, expiration + 25_000)
        // And lets go of the claim, or a flag falling within its 15 s would
        // wait that long to be settled.
        verify(redisTemplate).delete("timer_check_lock::$GAME")
    }

    @Test
    fun `a replica that has not noticed the wall settles nothing either - the windows decide, not its cache`() {
        // current() is cached for 5 s per JVM, so the other replica sees the
        // wall up to 5 s late. The recorded window is what the clock reads.
        val now = System.currentTimeMillis()
        val lastMoveAt = now - 30_000

        dueTimer(lastMoveAt, lastMoveAt + 20_000)
        given(maintenanceState.current()).willReturn(null)
        wallFor(Duration.ofSeconds(25))

        service.checkGameTimers(GAME)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(moneyService, ratingService)
    }

    @Test
    fun `the wall asked about is the one since the clock started`() {
        val now = System.currentTimeMillis()
        val lastMoveAt = now - 30_000

        dueTimer(lastMoveAt, lastMoveAt + 20_000)
        wallFor(Duration.ofSeconds(25))

        service.checkGameTimers(GAME)

        val from = ArgumentCaptor.forClass(Instant::class.java)

        verify(maintenanceState).downtimeBetween(nn(from.capture()), nn(any()))
        assertThat(from.value).isEqualTo(Instant.ofEpochMilli(lastMoveAt))
    }

    @Test
    fun `a flag that fell before the wall went up is lost as any other`() {
        // Out of time 10 s ago; the wall has been up for 5 of them.
        val now = System.currentTimeMillis()
        val lastMoveAt = now - 30_000

        dueTimer(lastMoveAt, lastMoveAt + 20_000)
        wallFor(Duration.ofSeconds(5))

        service.checkGameTimers(GAME)

        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(saved.value.winnerSide).isEqualTo(GameSide.BLACK)
    }

    // ---- the next move ----------------------------------------------------------

    @Test
    fun `the first move after the wall is not charged for it`() {
        // 1.e4 e5 100 s ago, then a 90 s wall: white thought for 10 s.
        val lastMoveAt = System.currentTimeMillis() - 100_000

        given(userService.getAuthenticatedUser(authentication)).willReturn(alice)
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(lastMoveAt, whiteTime = 180_000)))
        wallFor(Duration.ofSeconds(90))

        service.persistMove(
            authentication,
            GAME,
            StompGameMoveDto(fromSquare = "g1", toSquare = "f3", uci = "g1f3", time = 0L, number = 3),
        )

        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self).saveGame(nn(saved.capture()))
        assertThat(saved.value.whitePlayerTime).isBetween(180_000 - 10_000 - TICK, 180_000 - 10_000)
        assertThat(saved.value.lastMove?.whitePlayerTime).isEqualTo(saved.value.whitePlayerTime)
    }

    // ---- fixtures -----------------------------------------------------------------

    /** White's clock running since [lastMoveAt], indexed to fall at [expiration], which has passed. */
    private fun dueTimer(
        lastMoveAt: Long,
        expiration: Long,
    ) {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(lastMoveAt, whiteTime = 20_000)))
        given(cache.get(nn(any()), nn(eq(GameTimers::class.java)))).willReturn(GameTimers(GameSide.WHITE, expiration))
    }

    private fun wallFor(downtime: Duration) {
        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(downtime)
    }

    /** A staked blitz board after 1.e4 e5, black's move made at [lastMoveAt], white to move. */
    private fun board(
        lastMoveAt: Long,
        whiteTime: Int,
    ): Game {
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal("10"),
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 180_000,
                        variant = GameVariant.CLASSIC,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = alice,
                        whitePlayer = alice,
                        blackPlayer = bob,
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
                currentSide = GameSide.WHITE,
                sans = "e4 e5",
                halfMoves = 2,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
                whitePlayerTime = whiteTime,
                blackPlayerTime = 180_000,
            )

        return game.copy(
            allMoves =
                listOf("e2" to "e4", "e7" to "e5").mapIndexed { index, (from, to) ->
                    GameMove(
                        gameId = GAME,
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = from,
                        toSquare = to,
                        piece = 'P',
                        san = to,
                        uci = from + to,
                        side = if (index == 0) GameSide.WHITE else GameSide.BLACK,
                        time = if (index == 0) lastMoveAt - 5_000 else lastMoveAt,
                        whitePlayerTime = whiteTime,
                        blackPlayerTime = 180_000,
                    )
                },
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    companion object {
        private const val GAME = "g1"

        /** What a test may take between reading the clock and the service reading it. */
        private const val TICK = 1_000
    }
}
