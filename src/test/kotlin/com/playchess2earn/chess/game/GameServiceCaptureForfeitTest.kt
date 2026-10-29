package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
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
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.math.BigDecimal
import java.time.Duration
import java.util.Optional

/**
 * A required capture that stays down past its lapse in a Full game (GR-PRES-17,
 * EG-639): what the realtime sweep settles when a lapse runs out, and every
 * case in which it settles nothing.
 *
 * Once both sides have moved it is a forfeit, a loss like a disconnect's.
 * Before that the round is voided against the lapsed player, as GR-PRES-11
 * does; with both seats down it is voided against nobody. A room that cannot
 * be read, a capture back by the last look, a disconnect window and the
 * maintenance wall each stand the lapse down instead.
 */
class GameServiceCaptureForfeitTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val maintenanceState = mock(MaintenanceStatePort::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val reputationPort = mock(ReputationPort::class.java)
    private val captureLapses = mock(GameCaptureLapses::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOps = mock(ValueOperations::class.java) as ValueOperations<String, Any>
    private val runningGamesService = mock(RunningGamesService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val self = mock(GameService::class.java)

    /** What the last look at the room answers; null when the room cannot be read. */
    private var look: Set<GameSide>? = setOf(GameSide.WHITE)

    /** The boards the last look was asked about. */
    private val looked = mutableListOf<CaptureBoard>()

    private val service = build(AntiCheatProperties())

    private fun build(antiCheat: AntiCheatProperties) =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = gamePresenceService,
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = maintenanceState,
            ratingService = ratingService,
            redisTemplate = redisTemplate,
            runningGamesService = runningGamesService,
            userService = mock(com.playchess2earn.chess.user.UserService::class.java),
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = self,
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = reputationPort,
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = antiCheat,
            captureLapses = captureLapses,
            capture = GameCaptureProperties(),
            captureLook =
                CaptureLookPort { board ->
                    looked += board
                    look
                },
        )

    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun lobby() =
        LobbyGame(
            id = "g1",
            bet = BigDecimal("10"),
            timeLimit = GameTimeLimit.LIMITED,
            time = 180_000,
            variant = GameVariant.CLASSIC,
            recordable = true,
            side = GameSideSelection.RANDOM,
            creatorNickname = "u1",
            type = GameType.PUBLIC,
            creator = user(1L),
            whitePlayer = user(1L),
            blackPlayer = user(2L),
        )

    /** A staked Full board with [plies] of 1.e4 e5 played: both sides have moved, by default. */
    private fun game(
        status: GameStatus = GameStatus.PROGRESS,
        plies: Int = 2,
    ): Game {
        val game =
            Game(
                id = "g1",
                lobby = lobby(),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                whitePlayerNickname = "u1",
                blackPlayerNickname = "u2",
            )

        return game.copy(
            allMoves =
                listOf("e2" to "e4", "e7" to "e5").take(plies).mapIndexed { index, (from, to) ->
                    GameMove(
                        gameId = "g1",
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = from,
                        toSquare = to,
                        piece = 'P',
                        san = to,
                        uci = from + to,
                        side = if (index == 0) GameSide.WHITE else GameSide.BLACK,
                        time = 0L,
                        whitePlayerTime = 180_000,
                        blackPlayerTime = 180_000,
                    )
                },
        )
    }

    /** cleanUp() and the Redis claim both run on the settling path: keep them from NPEing. */
    private fun stubInfrastructure() {
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(redisTemplate.opsForValue()).willReturn(valueOps)
        given(valueOps.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(true)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java))))
            .willReturn(StompGameShortDto(id = "g1"))
        given(ratingService.settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString()))
            .willReturn(RatingService.Settlement(whiteDelta = -8, blackDelta = 8, whiteAfter = 1492, blackAfter = 1508))
        given(
            moneyService.settle(
                anyString(),
                nn(any(BigDecimal::class.java)),
                anyLong(),
                anyLong(),
                nn(any()),
            ),
        ).willReturn(SettlementSummary(stake = BigDecimal("10"), rake = BigDecimal("0.50"), settled = true))
    }

    /** White's lapse ran out a second ago on [game]; the room still shows white's capture down. */
    private fun whiteLapseDue(game: Game = game()) {
        given(captureLapses.deadlines("g1")).willReturn(mapOf(GameSide.WHITE to System.currentTimeMillis() - 1_000))
        given(gameRepository.findById("g1")).willReturn(Optional.of(game))
        stubInfrastructure()
    }

    private fun saved(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    private fun verifyNothingSettled() {
        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(moneyService, never()).settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), nn(any()))
        verify(moneyService, never()).cancelReserve(anyString())
    }

    /** Runs [block] with transaction synchronization on, the way a real sweep transaction has it. */
    private fun inTransaction(block: () -> Unit) {
        TransactionSynchronizationManager.initSynchronization()

        try {
            block()
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }
    }

    /** What the transaction manager does once the sweep's transaction has ended. */
    private fun complete(status: Int) {
        TransactionSynchronizationManager.getSynchronizations().forEach {
            if (status == TransactionSynchronization.STATUS_COMMITTED) it.afterCommit()
            it.afterCompletion(status)
        }
    }

    @Test
    @GameRule("GR-PRES-17")
    fun `an expired capture lapse once both sides have moved forfeits the game to the opponent`() {
        whiteLapseDue()

        service.checkCaptureDeadline("g1")

        val saved = saved()

        assertThat(saved.status).isEqualTo(GameStatus.FORFEIT)
        assertThat(saved.winnerSide).isEqualTo(GameSide.BLACK)
        assertThat(saved.currentSide).isNull()
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.CAPTURE_LOST)
        // Nobody chose it, as nobody chooses a disconnect.
        assertThat(saved.concludedBy).isNull()
        verify(ratingService).settle(nn(any()), nn(any()), nn(any()), eq(0.0), nn(eq("g1")))
        verify(moneyService).settle(
            lobbyGameId = "g1",
            stake = BigDecimal("10"),
            whiteUserId = 1L,
            blackUserId = 2L,
            winnerUserId = 2L,
        )
    }

    @Test
    fun `the last look is asked about the round being played, with its seats as they sit now`() {
        whiteLapseDue()

        service.checkCaptureDeadline("g1")

        assertThat(looked).containsExactly(CaptureBoard(gameId = "g1", roundNumber = 1, whiteUserId = 1L, blackUserId = 2L))
    }

    @Test
    fun `a lapse before both sides have moved voids the round against the lapsed player`() {
        whiteLapseDue(game(plies = 1))
        given(moneyService.cancelReserve("g1")).willReturn(true)

        service.checkCaptureDeadline("g1")

        val saved = saved()

        assertThat(saved.status).isEqualTo(GameStatus.CANCEL)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.CAPTURE_LOST)
        assertThat(saved.concludedBy).isEqualTo("u1")
        assertThat(saved.winnerSide).isNull()
        assertThat(saved.settled).isTrue()

        val charged = ArgumentCaptor.forClass(User::class.java)

        verify(moneyService).cancelReserve("g1")
        verify(moneyService).chargeCancelPenalty(nn(charged.capture()), nn(eq("g1")))
        assertThat(charged.allValues.map { it.id }).containsExactly(1L)
        verify(ratingService, never()).settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString())
        verify(reputationPort).recordLeftGame("u1", "g1")
    }

    @Test
    fun `both seats lapsed when the first falls due voids the round and charges nobody`() {
        val now = System.currentTimeMillis()

        whiteLapseDue()
        given(captureLapses.deadlines("g1")).willReturn(mapOf(GameSide.WHITE to now - 1_000, GameSide.BLACK to now + 10_000))
        given(moneyService.cancelReserve("g1")).willReturn(true)
        look = setOf(GameSide.WHITE, GameSide.BLACK)

        service.checkCaptureDeadline("g1")

        val saved = saved()

        assertThat(saved.status).isEqualTo(GameStatus.CANCEL)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.CAPTURE_LOST)
        assertThat(saved.concludedBy).isNull()
        assertThat(saved.winnerSide).isNull()
        assertThat(saved.settled).isTrue()
        verify(moneyService).cancelReserve("g1")
        verify(moneyService, never()).chargeCancelPenalty(nn(any(User::class.java)), anyString())
        verify(moneyService, never()).settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), nn(any()))
        verify(ratingService, never()).settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString())
        verify(reputationPort, never()).recordLeftGame(anyString(), anyString())
    }

    @Test
    fun `one seat down at the last look while the other's lapse still runs is that seat's loss alone`() {
        val now = System.currentTimeMillis()

        whiteLapseDue()
        given(captureLapses.deadlines("g1")).willReturn(mapOf(GameSide.WHITE to now - 1_000, GameSide.BLACK to now + 10_000))

        service.checkCaptureDeadline("g1")

        val saved = saved()

        assertThat(saved.status).isEqualTo(GameStatus.FORFEIT)
        assertThat(saved.winnerSide).isEqualTo(GameSide.BLACK)
    }

    @Test
    fun `a lapse that meets a disconnect window gives way to it`() {
        whiteLapseDue()
        given(gamePresenceService.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to System.currentTimeMillis() + 20_000))

        service.checkCaptureDeadline("g1")

        verifyNothingSettled()
        verify(captureLapses).disarm("g1", GameSide.WHITE)
        verify(gamePresenceService).publishQuietly("g1")
        verify(redisTemplate).delete("capture_check_lock::g1")
    }

    @Test
    fun `a room that cannot be read at the last look forfeits nobody`() {
        whiteLapseDue()
        look = null

        service.checkCaptureDeadline("g1")

        verifyNothingSettled()
        verify(captureLapses).clear("g1")
        verify(gamePresenceService).publishQuietly("g1")
        verify(redisTemplate).delete("capture_check_lock::g1")
    }

    @Test
    fun `a player whose capture is back by the last look keeps the game`() {
        whiteLapseDue()
        look = emptySet()

        service.checkCaptureDeadline("g1")

        verifyNothingSettled()
        verify(captureLapses).disarm("g1", GameSide.WHITE)
        verify(gamePresenceService).publishQuietly("g1")
        verify(redisTemplate).delete("capture_check_lock::g1")
    }

    @Test
    fun `a lapse that ran behind the maintenance wall forfeits nobody`() {
        whiteLapseDue()
        given(maintenanceState.wasDownBetween(nn(any()), nn(any()))).willReturn(true)

        service.checkCaptureDeadline("g1")

        verifyNothingSettled()
        verify(captureLapses).disarm("g1", GameSide.WHITE)
        verify(gamePresenceService).publishQuietly("g1")
    }

    @Test
    fun `a late lapse never overwrites a game that already ended`() {
        whiteLapseDue(game(GameStatus.FINISH))

        service.checkCaptureDeadline("g1")

        verifyNothingSettled()
        verify(captureLapses).clear("g1")
        verify(gamePresenceService, never()).clear(anyString())
        assertThat(looked).isEmpty()
    }

    @Test
    fun `a lapse not yet due is swept again when it is`() {
        val later = System.currentTimeMillis() + 15_000

        given(captureLapses.deadlines("g1")).willReturn(mapOf(GameSide.WHITE to later))
        stubInfrastructure()

        service.checkCaptureDeadline("g1")

        verify(captureLapses).sweepAgainAt("g1", later)
        verify(valueOps, never()).setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))
        verify(gameRepository, never()).findById(anyString())
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `an index entry with no lapse behind it is dropped`() {
        given(captureLapses.deadlines("g1")).willReturn(emptyMap())

        service.checkCaptureDeadline("g1")

        verify(captureLapses).clear("g1")
        verify(gameRepository, never()).findById(anyString())
    }

    @Test
    fun `a lapse another replica has claimed is left to it`() {
        whiteLapseDue()
        given(valueOps.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(false)

        service.checkCaptureDeadline("g1")

        verify(valueOps).setIfAbsent("capture_check_lock::g1", "1", Duration.ofSeconds(5))
        verify(gameRepository, never()).findById(anyString())
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `with the anti-cheat switch off a lapse forfeits nobody`() {
        whiteLapseDue()

        build(AntiCheatProperties(enabled = false)).checkCaptureDeadline("g1")

        verifyNothingSettled()
        verify(captureLapses).clear("g1")
        assertThat(looked).isEmpty()
    }

    @Test
    fun `a game lost to a lapse drops its capture lapses once the end commits`() {
        whiteLapseDue()

        inTransaction {
            service.checkCaptureDeadline("g1")

            verify(captureLapses, never()).clear("g1")

            complete(TransactionSynchronization.STATUS_COMMITTED)

            verify(captureLapses).clear("g1")
        }
    }

    @Test
    fun `a forfeit that rolls back keeps the lapse that retries it, and lets its claim go`() {
        whiteLapseDue()
        given(self.saveGame(nn(any(Game::class.java)))).willThrow(IllegalStateException("games row moved"))

        inTransaction {
            assertThatThrownBy { service.checkCaptureDeadline("g1") }.isInstanceOf(IllegalStateException::class.java)

            complete(TransactionSynchronization.STATUS_ROLLED_BACK)
        }

        verify(captureLapses, never()).clear("g1")
        verify(redisTemplate).delete("capture_check_lock::g1")
    }
}
