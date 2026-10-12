package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.security.core.Authentication
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.math.BigDecimal
import java.time.Duration
import java.util.Date
import java.util.Optional
import java.util.concurrent.TimeUnit

/**
 * The move clock in Redis against the saved game (EG-518).
 *
 * The saved game is the clock: the side on move, the time stored on the last
 * ply, when that ply was made. The sweep, however, judged a flag by the Redis
 * payload -- its side lost, from its deadline -- and the payload and the index
 * entry were not always written from the saved game: inside a transaction that
 * could roll back, at the moment of the write rather than of the ply, over a
 * newer entry at boot, or not at all when a replica died between the commit
 * and Redis. The last left the previous move's clock behind, and the sweep
 * then timed out the player who had just moved.
 *
 * These run against a real Redis, with the application's cache and template:
 * the bytes the sweep reads are the bytes the writers write.
 */
class GameServiceClockTest : RedisTest() {
    private val gameRepository =
        mock(GameRepository::class.java).also {
            // The row's series score, which every save frames (EG-549).
            given(it.findSeriesScore(anyString())).willReturn(SeriesScoreCounters(0, 0))
        }
    private val entityManager = mock(EntityManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val userService = mock(UserService::class.java)
    private val maintenanceState = mock(MaintenanceStatePort::class.java)
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)
    private val registry = SimpleMeterRegistry()
    private val index = GameClockIndex(redisTemplate)

    private val service =
        GameService(
            cacheManager = RedisTest.cacheManager,
            entityManager = entityManager,
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = gamePresenceService,
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = maintenanceState,
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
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
            timeoutMetrics = GameTimeoutMetrics(registry, GameTimeoutProperties(frozenClock = Duration.ofSeconds(60))),
            now = { NOW },
        )

    @BeforeEach
    fun stubInfrastructure() {
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(StompGameDto(id = GAME))
        given(gameMapper.mapToStompDto(nn(any(Game::class.java)))).willReturn(StompGameDto(id = GAME))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(StompGameShortDto(id = GAME))
        given(gamePresenceService.offlineDeadlines(GAME)).willReturn(emptyMap())
        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(Duration.ZERO)
        // The save Hibernate makes: the row it returns carries the version
        // the update wrote.
        given(entityManager.merge(nn(any(Game::class.java)))).willAnswer { call ->
            (call.arguments[0] as Game).also { ReflectionTestUtils.setField(it, "version", it.version + 1) }
        }
    }

    @AfterEach
    fun clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization()
    }

    // ---- the sweep judges the saved game -----------------------------------------

    @Test
    @GameRule("GR-CLOCK-12")
    fun `a clock left over from the last move does not flag the player who just made it`() {
        // White played 2.Nf3 a second ago; the replica died between its commit
        // and Redis, so Redis still has white's clock as black's reply armed
        // it -- run out since. The saved game has black on move with 170 s.
        stored(board(plies = OPENING + NF3, lastPlyAt = NOW - 1_000, version = 9))
        index.arm(GAME, version = 8, side = GameSide.WHITE, deadline = NOW - 2_000)

        service.checkGameTimers(GAME)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        // Armed again as the saved game has it, and the claim let go.
        assertThat(payload()).isEqualTo(GameTimers(GameSide.BLACK, NOW - 1_000 + 170_000))
        assertThat(score()).isEqualTo((NOW - 1_000 + 170_000).toDouble())
        assertThat(redisTemplate.hasKey(CLAIM)).isFalse()
    }

    @Test
    fun `an entry due before the saved clock runs out is armed again, and nothing is settled`() {
        // Black has 170 s from a ply 100 s ago: 70 s left.
        stored(board(plies = OPENING + NF3, lastPlyAt = NOW - 100_000, version = 9))
        index.arm(GAME, version = 8, side = GameSide.BLACK, deadline = NOW - 5_000)

        service.checkGameTimers(GAME)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        assertThat(score()).isEqualTo((NOW + 70_000).toDouble())
        assertThat(redisTemplate.hasKey(CLAIM)).isFalse()
    }

    @Test
    fun `a clock that has run out is lost by the side the saved game has on move, whatever Redis says`() {
        // Black had 30 s from a ply 31 s ago; Redis has white on move.
        stored(board(plies = OPENING + NF3, lastPlyAt = NOW - 31_000, blackTime = 30_000, version = 9))
        index.arm(GAME, version = 8, side = GameSide.WHITE, deadline = NOW - 1_000)

        service.checkGameTimers(GAME)

        val saved = savedGame()

        assertThat(saved.status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(saved.winnerSide).isEqualTo(GameSide.WHITE)
        assertThat(saved.blackPlayerTime).isZero()
        assertThat(saved.whitePlayerTime).isEqualTo(170_000)
        // The metric is told the saved game's loser too: black, 30 s on the
        // last ply -- time trouble. White's 170 s would have read as a client
        // that froze.
        assertThat(count(GameTimeoutMetrics.CLOCK)).isEqualTo(1.0)
        assertThat(count(GameTimeoutMetrics.FROZEN)).isZero()
    }

    // ---- writes land at the commit, from the saved game ----------------------------

    @Test
    fun `a saved move arms the clock of the side now on move, from the time of the ply`() {
        // Not from the moment the write runs: a write that waited would hand
        // back the time it waited.
        val move = board(plies = OPENING + NF3, lastPlyAt = NOW - 4_000, version = 8)

        inTransaction {
            service.saveGame(move)

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        assertThat(payload()).isEqualTo(GameTimers(GameSide.BLACK, NOW - 4_000 + 170_000))
        assertThat(score()).isEqualTo((NOW - 4_000 + 170_000).toDouble())
    }

    @Test
    fun `a save that rolled back arms nothing`() {
        index.arm(GAME, version = 8, side = GameSide.WHITE, deadline = NOW + 60_000)

        inTransaction {
            service.saveGame(board(plies = OPENING + NF3, lastPlyAt = NOW - 4_000, version = 8))

            complete(TransactionSynchronization.STATUS_ROLLED_BACK)
        }

        assertThat(payload()).isEqualTo(GameTimers(GameSide.WHITE, NOW + 60_000))
        assertThat(score()).isEqualTo((NOW + 60_000).toDouble())
    }

    @Test
    fun `a +15 s whose transaction rolled back leaves the clock in Redis as it was`() {
        // Bob gives alice, on move, 15 s; the command loses its race with a
        // move and rolls back. The index used to keep the 15 s anyway.
        val deadline = clockedForAlice()

        inTransaction {
            addTimeFrom(BOB)

            complete(TransactionSynchronization.STATUS_ROLLED_BACK)
        }

        assertThat(payload()).isEqualTo(GameTimers(GameSide.WHITE, deadline))
        assertThat(score()).isEqualTo(deadline.toDouble())
    }

    @Test
    fun `a +15 s that committed moves the deadline by exactly the gift, both halves`() {
        val deadline = clockedForAlice()

        inTransaction {
            addTimeFrom(BOB)

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        assertThat(payload()).isEqualTo(GameTimers(GameSide.WHITE, deadline + 15_000))
        assertThat(score()).isEqualTo((deadline + 15_000).toDouble())
    }

    @Test
    fun `the +15 s counter expires a day after the round's first gift`() {
        // It counted with INCR and set its TTL in a second call, on the first
        // gift only: a lost second call left a counter that never expired
        // (EG-526).
        clockedForAlice()

        inTransaction {
            addTimeFrom(BOB)

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        assertThat(RedisTest.stringRedisTemplate.getExpire(BOB_GIFTS, TimeUnit.MILLISECONDS))
            .isBetween(1L, Duration.ofDays(1).toMillis())
    }

    @Test
    fun `a +15 s counter left with no TTL gets one on the next gift`() {
        RedisTest.stringRedisTemplate.opsForValue().set(BOB_GIFTS, "1")
        clockedForAlice()

        inTransaction {
            addTimeFrom(BOB)

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        assertThat(RedisTest.stringRedisTemplate.opsForValue().get(BOB_GIFTS)).isEqualTo("2")
        assertThat(RedisTest.stringRedisTemplate.getExpire(BOB_GIFTS, TimeUnit.MILLISECONDS))
            .isBetween(1L, Duration.ofDays(1).toMillis())
    }

    @Test
    fun `a +15 s to the side waiting leaves the running deadline as it was`() {
        // The waiting side's deadline is computed when the clock reaches it.
        val deadline = clockedForAlice()

        inTransaction {
            addTimeFrom(ALICE)

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        assertThat(payload()).isEqualTo(GameTimers(GameSide.WHITE, deadline))
        assertThat(score()).isEqualTo(deadline.toDouble())
    }

    @Test
    fun `a takeback to before both sides had moved stops the clock`() {
        // GR-CLOCK-01: no clock runs on one ply.
        index.arm(GAME, version = 7, side = GameSide.WHITE, deadline = NOW + 60_000)

        inTransaction {
            service.saveGame(board(plies = listOf(E4), lastPlyAt = NOW - 30_000, status = GameStatus.REVERT_MOVE, version = 7))

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        assertThat(payload()).isNull()
        assertThat(score()).isNull()
    }

    @Test
    fun `after a takeback the sweep counts down to the clock the frames show`() {
        // The owner's decision (EG-518, 2026-10-08): the time spent on the
        // move taken back, and on agreeing to it, is not given back -- the
        // frames count black's clock from the ply restored, and now the sweep
        // does too. 2...Nc6 taken back: black has the 30 s stored on 2.Nf3,
        // played 20 s ago.
        val restoredAt = System.currentTimeMillis() - 20_000
        val takenBack =
            board(plies = OPENING + NF3, lastPlyAt = restoredAt, blackTime = 30_000, status = GameStatus.REVERT_MOVE, version = 9)

        inTransaction {
            service.saveGame(takenBack)

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        val frame = frames().mapToStompDto(takenBack)

        assertThat(payload()).isEqualTo(GameTimers(GameSide.BLACK, restoredAt + 30_000))
        assertThat(score()!! - System.currentTimeMillis()).isCloseTo(frame.blackPlayerTime!!.toDouble(), within(TICK.toDouble()))
    }

    // ---- the index is put back from the saved games ---------------------------------

    @Test
    fun `the index is put back from the saved games, and what is already current is left alone`() {
        // current: armed from version 7, and the sweep has it looked at later
        // for the wall -- a rewrite would throw that away.
        // lost: the write never reached Redis.
        // behind: the replica died between version 9's commit and Redis.
        val current = board(id = "current", plies = OPENING, lastPlyAt = NOW - 10_000, version = 7)
        val lost = board(id = "lost", plies = OPENING + NF3, lastPlyAt = NOW - 20_000, version = 3)
        val behind = board(id = "behind", plies = OPENING + NF3, lastPlyAt = NOW - 30_000, version = 9)

        index.arm("current", version = 7, side = GameSide.WHITE, deadline = NOW + 160_000, sweepAt = NOW + 185_000)
        index.arm("behind", version = 8, side = GameSide.WHITE, deadline = NOW - 1_000)
        listOf(current, lost, behind).forEach { given(gameRepository.findById(it.id)).willReturn(Optional.of(it)) }
        given(gameRepository.findClockVersions(GameTimeLimit.LIMITED, CLOCK_STATUSES))
            .willReturn(listOf(clockVersion("current", 7), clockVersion("lost", 3), clockVersion("behind", 9)))

        service.reconcileClocks()

        assertThat(score("current")).isEqualTo((NOW + 185_000).toDouble())
        assertThat(score("lost")).isEqualTo((NOW - 20_000 + 170_000).toDouble())
        assertThat(score("behind")).isEqualTo((NOW - 30_000 + 170_000).toDouble())
        assertThat(payload("behind")).isEqualTo(GameTimers(GameSide.BLACK, NOW - 30_000 + 170_000))
        verify(gameRepository, never()).findById("current")
    }

    // ---- fixtures -----------------------------------------------------------------

    private fun stored(game: Game) {
        given(gameRepository.findById(game.id)).willReturn(Optional.of(game))
    }

    /** 1.e4 e5, alice (white) on move with 170 s from black's ply 10 s ago, armed as saved. Returns the deadline. */
    private fun clockedForAlice(): Long {
        val board = board(plies = OPENING, lastPlyAt = NOW - 10_000, version = 7)

        stored(board)
        index.arm(GAME, version = 7, side = GameSide.WHITE, deadline = NOW - 10_000 + 170_000)
        // The save is the real one, so its commit is what writes the clock.
        given(self.saveGame(nn(any(Game::class.java)))).willAnswer { service.saveGame(it.arguments[0] as Game) }

        return NOW - 10_000 + 170_000
    }

    private fun addTimeFrom(sender: User) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)

        service.persistInteraction(
            authentication,
            GAME,
            StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.ADD_TIME),
        )
    }

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    private fun payload(gameId: String = GAME): GameTimers? =
        RedisTest.cacheManager.getCache("timers_cache")!!.get(gameId, GameTimers::class.java)

    private fun score(gameId: String = GAME): Double? = redisTemplate.opsForZSet().score(GameService.TIMER_DEADLINES, gameId)

    private fun count(kind: String) = registry.counter(GameTimeoutMetrics.METER, "kind", kind).count()

    private fun clockVersion(
        id: String,
        version: Long,
    ) = object : GameClockVersion {
        override val id = id
        override val version = version
    }

    private fun frames() =
        GameMapperImpl(
            LobbyMapperImpl(UserMapperImpl()).also {
                ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java))
            },
            GameMoveMapperImpl(),
        ).also {
            ReflectionTestUtils.setField(
                it,
                "frameSettings",
                GameFrameSettings(MoneyProperties(), GameDisconnectProperties(), GameFirstMoveProperties()),
            )
        }

    /** Runs [block] with transaction synchronization on, as the save's transaction has it. */
    private fun inTransaction(block: () -> Unit) {
        TransactionSynchronizationManager.initSynchronization()

        try {
            block()
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }
    }

    /** What the transaction manager does once the transaction has ended. */
    private fun complete(status: Int) {
        TransactionSynchronizationManager.getSynchronizations().forEach {
            if (status == TransactionSynchronization.STATUS_COMMITTED) it.afterCommit()
            it.afterCompletion(status)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    data class Ply(
        val from: String,
        val to: String,
        val piece: Char,
        val san: String,
    )

    /**
     * A casual blitz board alice (white) and bob (black) are playing, saved at
     * [version]: [plies] on it, the last made at [lastPlyAt] and each before it
     * 5 s earlier, the side to move the one they leave on move. Both clocks
     * read 170 s unless given, on the board and on every ply.
     */
    private fun board(
        id: String = GAME,
        plies: List<Ply>,
        lastPlyAt: Long,
        whiteTime: Int = 170_000,
        blackTime: Int = 170_000,
        status: GameStatus = GameStatus.PROGRESS,
        version: Long,
    ): Game {
        val game =
            Game(
                id = id,
                lobby =
                    LobbyGame(
                        id = id,
                        bet = BigDecimal.ZERO,
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 180_000,
                        variant = GameVariant.CLASSIC,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = ALICE,
                        whitePlayer = ALICE,
                        blackPlayer = BOB,
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                currentSide = if (plies.size % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                sans = plies.joinToString(" ") { it.san },
                halfMoves = plies.size,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
                whitePlayerTime = whiteTime,
                blackPlayerTime = blackTime,
                version = version,
            )

        return game.copy(
            createdAt = Date(NOW - 600_000),
            allMoves =
                plies.mapIndexed { index, ply ->
                    GameMove(
                        gameId = id,
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = ply.from,
                        toSquare = ply.to,
                        piece = ply.piece,
                        san = ply.san,
                        uci = ply.from + ply.to,
                        side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                        time = lastPlyAt - (plies.lastIndex - index) * 5_000L,
                        whitePlayerTime = whiteTime,
                        blackPlayerTime = blackTime,
                    )
                },
        )
    }

    companion object {
        private const val GAME = "g1"
        private const val CLAIM = "timer_check_lock::$GAME"

        /** Bob's (black's) "+15 s" counter in round 1. */
        private const val BOB_GIFTS = "game_add_time::$GAME::1::BLACK"

        /** The service's "now". */
        private const val NOW = 1_790_000_000_000L

        /** What a test may take between reading the clock and the mapper reading it. */
        private const val TICK = 1_000L

        private val CLOCK_STATUSES =
            listOf(GameStatus.PROGRESS, GameStatus.OFFER_DRAW, GameStatus.OFFER_REVERT_MOVE, GameStatus.REVERT_MOVE)

        private val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        private val BOB = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

        private val E4 = Ply("e2", "e4", 'P', "e4")
        private val OPENING = listOf(E4, Ply("e7", "e5", 'p', "e5"))
        private val NF3 = Ply("g1", "f3", 'N', "Nf3")
    }
}
