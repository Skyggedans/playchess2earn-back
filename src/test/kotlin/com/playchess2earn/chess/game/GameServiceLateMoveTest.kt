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
import com.playchess2earn.chess.shared.event.EvaluatePositionEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.scalachesswrapper.LichessGame
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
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
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.math.BigDecimal
import java.time.Duration
import java.util.Optional

/**
 * A move that arrives after the mover's flag has fallen (EG-516, owner
 * decisions of 2026-10-05).
 *
 * Nothing on the move path read the clock. The half-move was played on the
 * board before any clock code ran, `updatePlayerTimes` charged the time spent
 * with no check that any was left, and only the 1 s sweep ended a game on
 * time. A move that beat the sweep was played and framed with a negative clock
 * -- or, with an increment larger than the overrun, a positive one: the flag
 * erased. The move's own timer write then replaced the deadline that would
 * have settled it. The sweep's claim made it worse: it was never let go, so a
 * sweep that rolled back left the flag unjudged on every replica for 15 s.
 *
 * A move now reads the mover's clock first, with the sweep's arithmetic and at
 * the sweep's moment. At zero or below the game is lost on time there and then,
 * as the sweep would have settled it, and the move is not played. No allowance
 * is made for the network: the owner chose the strict rule.
 */
class GameServiceLateMoveTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val cache = mock(Cache::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val runningGamesService = mock(RunningGamesService::class.java)
    private val userService = mock(UserService::class.java)
    private val maintenanceState = mock(MaintenanceStatePort::class.java)
    private val registry = SimpleMeterRegistry()

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val values = mock(ValueOperations::class.java) as ValueOperations<String, Any>
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)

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
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = maintenanceState,
            ratingService = ratingService,
            redisTemplate = redisTemplate,
            runningGamesService = runningGamesService,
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
        // An empty board cache: the position is rebuilt from the game's SAN list.
        given(cacheManager.getCache(anyString())).willReturn(cache)
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(redisTemplate.opsForValue()).willReturn(values)
        given(values.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(true)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(StompGameDto(id = GAME))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(StompGameShortDto(id = GAME))
        given(gamePresenceService.offlineDeadlines(GAME)).willReturn(emptyMap())
        given(ratingService.settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString()))
            .willReturn(RatingService.Settlement(whiteDelta = -8, blackDelta = 8, whiteAfter = 1492, blackAfter = 1508))
        given(moneyService.settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), nn(any())))
            .willReturn(SettlementSummary(stake = BigDecimal("10"), rake = BigDecimal("0.50"), settled = true))
    }

    // ---- the flag has fallen -----------------------------------------------------

    @Test
    @GameRule("GR-CLOCK-10")
    fun `a move that arrives after the flag is not played - the game is lost on time, and the increment gives nothing back`() {
        // White had 500 ms when black replied 2 s ago. With +2 s a move it
        // used to leave white 500 - 2000 + 2000 = 500 ms, the flag erased.
        stub(ALICE, board(whiteTime = 500, lastPlyAgoMs = 2_000, increment = 2_000))

        val outcome = move("g1", "f3", number = 3)

        assertThat(outcome.flagFell).isTrue()

        val saved = savedGame()

        assertThat(saved.status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.TIMEOUT)
        assertThat(saved.winnerSide).isEqualTo(GameSide.BLACK)
        assertThat(saved.whitePlayerTime).isZero()
        assertThat(saved.currentSide).isNull()
        // Nf3 is not on the board.
        assertThat(saved.moves).hasSize(2)
        assertThat(saved.sans).isEqualTo("e4 e5")

        verify(ratingService).settle(nn(any()), nn(any()), nn(any()), eq(0.0), anyString())

        val winner = ArgumentCaptor.forClass(Long::class.java)

        verify(moneyService).settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), winner.capture())
        assertThat(winner.value).isEqualTo(BOB.id)
    }

    @Test
    fun `without an increment the late move is the same loss, not a clock below zero`() {
        // It used to be stored as 20 000 - 22 000 = -2 000 ms, and framed so.
        stub(ALICE, board(whiteTime = 20_000, lastPlyAgoMs = 22_000))

        val outcome = move("g1", "f3", number = 3)

        assertThat(outcome.flagFell).isTrue()
        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(savedGame().whitePlayerTime).isZero()
    }

    @ParameterizedTest
    @EnumSource(value = GameStatus::class, names = ["PROGRESS", "OFFER_DRAW", "OFFER_REVERT_MOVE", "REVERT_MOVE"])
    fun `the flag is read on every board a move may be played on`(status: GameStatus) {
        stub(ALICE, board(whiteTime = 500, lastPlyAgoMs = 2_000, status = status))

        val outcome = move("g1", "f3", number = 3)

        assertThat(outcome.flagFell).isTrue()
        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(savedGame().winnerSide).isEqualTo(GameSide.BLACK)
    }

    @Test
    fun `a move that is not legal after the flag still loses on time, not as an illegal move`() {
        // The clock is read before the board is asked: the flag fell first.
        stub(ALICE, board(whiteTime = 500, lastPlyAgoMs = 2_000))

        val outcome = move("g1", "g3", number = 3)

        assertThat(outcome.flagFell).isTrue()
        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
    }

    @Test
    fun `a drop after the flag is the same loss`() {
        // Crazyhouse after 2...Qxd5: white holds a pawn, and its flag fell a
        // second and a half ago.
        stub(ALICE, board(whiteTime = 500, lastPlyAgoMs = 2_000, plies = EXCHANGED, variant = GameVariant.CRAZY_HOUSE))

        val outcome =
            service.persistMove(
                authentication,
                GAME,
                StompGameMoveDto(fromSquare = null, toSquare = "e3", uci = "P@e3", time = 0L, number = 5),
            )

        assertThat(outcome.flagFell).isTrue()
        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(savedGame().moves).hasSize(4)
    }

    // ---- what the flag does not touch ------------------------------------------

    @Test
    fun `with time left the move is played and charged as before, and nothing is settled`() {
        stub(ALICE, board(whiteTime = 180_000, lastPlyAgoMs = 10_000, increment = 2_000))

        val outcome = move("g1", "f3", number = 3)

        assertThat(outcome.flagFell).isFalse()

        val saved = savedGame()

        assertThat(saved.status).isEqualTo(GameStatus.PROGRESS)
        assertThat(saved.moves).hasSize(3)
        assertThat(saved.whitePlayerTime).isEqualTo(180_000 - 10_000 + 2_000)
        assertThat(saved.lastMove?.whitePlayerTime).isEqualTo(saved.whitePlayerTime)
        verifyNoInteractions(ratingService, moneyService)
    }

    @Test
    fun `the time the wall was up is not the mover's`() {
        // 20 s on the clock, black replied 30 s ago, and the wall took 25 s of
        // them (GR-CLOCK-09): white has thought for 5 s and has 15 s left.
        stub(ALICE, board(whiteTime = 20_000, lastPlyAgoMs = 30_000))
        wallFor(Duration.ofSeconds(25))

        val outcome = move("g1", "f3", number = 3)

        assertThat(outcome.flagFell).isFalse()
        assertThat(savedGame().whitePlayerTime).isEqualTo(15_000)
        verifyNoInteractions(ratingService, moneyService)
    }

    @ParameterizedTest
    @EnumSource(value = GameStatus::class, names = ["START", "OFFER_DRAW", "REVERT_MOVE"])
    fun `before both sides have moved no clock runs, so a slow first move is played`(status: GameStatus) {
        // White's 1.e4 was 30 s ago and black's clock reads 20 s: no clock
        // runs before black's first move (GR-CLOCK-01) -- the first-move
        // deadline is EG-492's, not this. A takeback to one ply, or a draw
        // offered over it, leaves the board where it was.
        stub(BOB, board(blackTime = 20_000, lastPlyAgoMs = 30_000, status = status, plies = listOf(E4)))

        val outcome = move("e7", "e5", number = 2)

        assertThat(outcome.flagFell).isFalse()
        assertThat(savedGame().moves).hasSize(2)
        assertThat(savedGame().blackPlayerTime).isEqualTo(20_000)
        verifyNoInteractions(ratingService, moneyService)
    }

    @Test
    fun `the opponent's move sent after the flag is refused out of turn, and settles nothing`() {
        stub(BOB, board(whiteTime = 500, lastPlyAgoMs = 2_000))

        refusedWith(StompErrorCode.NOT_YOUR_TURN) { move("d7", "d6", number = 3) }

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(ratingService, moneyService)
    }

    @Test
    fun `a late copy of a ply already played is refused as out of order, and settles nothing`() {
        // Retries and replays name a ply the board has moved past; checked
        // ahead of the clock, they change nothing (GameCommandIdempotencyTest).
        stub(ALICE, board(whiteTime = 500, lastPlyAgoMs = 2_000))

        refusedWith(StompErrorCode.MOVE_OUT_OF_ORDER) { move("e2", "e4", number = 1) }

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(ratingService, moneyService)
    }

    // ---- the boundary ------------------------------------------------------------

    @Test
    fun `a clock at exactly zero has run out - the sweep calls a deadline equal to now due`() {
        stub(ALICE, board(whiteTime = 500, lastPlyAgoMs = 500, increment = 2_000))

        assertThat(move("g1", "f3", number = 3).flagFell).isTrue()
        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
    }

    @Test
    fun `a clock with a millisecond left plays the move and earns the increment`() {
        stub(ALICE, board(whiteTime = 500, lastPlyAgoMs = 499, increment = 2_000))

        assertThat(move("g1", "f3", number = 3).flagFell).isFalse()
        assertThat(savedGame().whitePlayerTime).isEqualTo(1 + 2_000)
    }

    @Test
    fun `behind a wall the boundary moves by the wall's length`() {
        stub(ALICE, board(whiteTime = 500, lastPlyAgoMs = 800))
        wallFor(Duration.ofMillis(300))

        assertThat(move("g1", "f3", number = 3).flagFell).isTrue()
    }

    @Test
    fun `behind a wall a millisecond short of the boundary the move is played`() {
        stub(ALICE, board(whiteTime = 500, lastPlyAgoMs = 799))
        wallFor(Duration.ofMillis(300))

        assertThat(move("g1", "f3", number = 3).flagFell).isFalse()
        assertThat(savedGame().whitePlayerTime).isEqualTo(1)
    }

    // ---- after the commit ----------------------------------------------------------

    @Test
    fun `the late mover is refused as the sweep's loser is, and the table gets the timeout`() {
        // GAME_NOT_STARTED is what a move gets today when the sweep was first:
        // the client resyncs without a word, and the TIMEOUT frame and its
        // "You ran out of time" card say the rest. A new code would need a
        // client release first.
        val settled =
            board(whiteTime = 500, lastPlyAgoMs = 2_000).copy(
                status = GameStatus.TIMEOUT,
                conclusionReason = GameConclusionReason.TIMEOUT,
                winnerSide = GameSide.BLACK,
                currentSide = null,
                whitePlayerTime = 0,
            )
        val frame = StompGameDto(id = GAME, status = GameStatus.TIMEOUT)
        val shortFrame = StompGameShortDto(id = GAME, status = GameStatus.TIMEOUT)

        given(self.persistMove(nn(any()), anyString(), nn(any())))
            .willReturn(
                GameService.MoveOutcome(
                    updatedGame = settled,
                    gameDto = frame,
                    lichessGame = LichessGame.create("standard", listOf("e4", "e5")),
                    nextMoveSide = GameSide.BLACK,
                    flagFell = true,
                ),
            )
        given(gameMapper.mapToStompShortDto(frame)).willReturn(shortFrame)

        refusedWith(StompErrorCode.GAME_NOT_STARTED) {
            service.move(authentication, GAME, StompGameMoveDto(fromSquare = "g1", toSquare = "f3", uci = "g1f3", time = 0L, number = 3))
        }

        assertThat(publishedTo("/topic/game/$GAME")).containsExactly(shortFrame)
        verify(runningGamesService).updateCachesAndSend(settled)
        // No clock is armed for black, no board is cached, nothing is
        // evaluated: the round is over.
        verify(zSet, never()).add(anyString(), nn(any()), anyDouble())
        verify(cache, never()).put(nn(any()), nn(any()))
        verify(eventPublisher, never()).publishEvent(nn(any(EvaluatePositionEvent::class.java)))
    }

    // ---- the metric ----------------------------------------------------------------

    @Test
    fun `a move after the flag is a loss on the clock, however much the last ply left`() {
        // 90 s on the last ply is over the frozen-client line, and the player
        // was connected -- but they moved, a second late. That is time trouble,
        // not a client that froze.
        stub(ALICE, board(whiteTime = 90_000, lastPlyAgoMs = 91_000))

        assertThat(move("g1", "f3", number = 3).flagFell).isTrue()

        assertThat(count(GameTimeoutMetrics.CLOCK)).isEqualTo(1.0)
        assertThat(count(GameTimeoutMetrics.FROZEN)).isZero()
    }

    @Test
    fun `a late move whose timeout could not be saved is not counted`() {
        stub(ALICE, board(whiteTime = 90_000, lastPlyAgoMs = 91_000))
        given(self.saveGame(nn(any(Game::class.java)))).willThrow(IllegalStateException("db down"))

        assertThatThrownBy { move("g1", "f3", number = 3) }.isInstanceOf(IllegalStateException::class.java)

        assertThat(registry.find(GameTimeoutMetrics.METER).counters().map { it.count() }).containsOnly(0.0)
    }

    // ---- the sweep's claim ---------------------------------------------------------

    @Test
    fun `the sweep claims a flag for five seconds, not fifteen`() {
        dueTimer()

        inTransaction { service.checkGameTimers(GAME) }

        verify(values).setIfAbsent("timer_check_lock::$GAME", "1", Duration.ofSeconds(5))
    }

    @Test
    fun `a sweep that rolled back lets its claim go, so the next tick on any replica judges the flag`() {
        // A move or an offer committed first (an optimistic-lock clash), or the
        // money failed: the claim used to stand for its whole TTL, and every
        // move the flagged player made meanwhile was played.
        dueTimer()
        given(self.saveGame(nn(any(Game::class.java)))).willThrow(IllegalStateException("games row moved"))

        inTransaction {
            assertThatThrownBy { service.checkGameTimers(GAME) }.isInstanceOf(IllegalStateException::class.java)

            complete(TransactionSynchronization.STATUS_ROLLED_BACK)
        }

        verify(redisTemplate).delete("timer_check_lock::$GAME")
    }

    @Test
    fun `a sweep that committed keeps its claim until the timer it settled is gone`() {
        dueTimer()

        inTransaction {
            service.checkGameTimers(GAME)

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        verify(self).saveGame(nn(any(Game::class.java)))
        verify(redisTemplate, never()).delete("timer_check_lock::$GAME")
    }

    // ---- fixtures -----------------------------------------------------------------

    private fun stub(
        sender: User,
        game: Game,
    ) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game))
    }

    private fun move(
        from: String,
        to: String,
        number: Int,
    ): GameService.MoveOutcome =
        service.persistMove(
            authentication,
            GAME,
            StompGameMoveDto(fromSquare = from, toSquare = to, uci = from + to, time = 0L, number = number),
        )

    /** White's flag, indexed by the move that armed it, fell a second ago; white had 3 s left. */
    private fun dueTimer() {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(whiteTime = 3_000, lastPlyAgoMs = 4_000)))
        given(cache.get(nn(any()), nn(eq(GameTimers::class.java)))).willReturn(GameTimers(GameSide.WHITE, NOW - 1_000))
    }

    private fun wallFor(downtime: Duration) {
        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(downtime)
    }

    private fun refusedWith(
        code: StompErrorCode,
        call: () -> Unit,
    ) = assertThatThrownBy(call)
        .isInstanceOfSatisfying(GameException::class.java) { assertThat(it.code).isEqualTo(code) }

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self, atLeastOnce()).saveGame(nn(saved.capture()))

        return saved.value
    }

    private fun publishedTo(destination: String): List<Any> {
        val events = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture())

        return events.allValues
            .filterIsInstance<StompSendEvent>()
            .filter { it.destination == destination }
            .map { it.payload }
    }

    private fun count(kind: String) = registry.counter(GameTimeoutMetrics.METER, "kind", kind).count()

    /** Runs [block] with transaction synchronization on, the way the sweep's transaction has it. */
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

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** A ply of the record: [from] is null for a drop. */
    data class Ply(
        val from: String?,
        val to: String,
        val piece: Char,
        val san: String,
        val uci: String = from + to,
    )

    /**
     * A staked board alice (white) and bob (black) are playing, [plies] on it,
     * the last made [lastPlyAgoMs] before [NOW] and each before it 5 s
     * earlier. The side to move is the one the plies leave on move. An offer
     * on the board is bob's; a granted takeback leaves none.
     */
    private fun board(
        whiteTime: Int = 180_000,
        blackTime: Int = 180_000,
        lastPlyAgoMs: Long,
        increment: Int = 0,
        status: GameStatus = GameStatus.PROGRESS,
        plies: List<Ply> = OPENING,
        variant: GameVariant = GameVariant.CLASSIC,
    ): Game {
        val lastPlyAt = NOW - lastPlyAgoMs
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal("10"),
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 180_000,
                        timeIncrement = increment,
                        variant = variant,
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
                offerNickname = if (status == GameStatus.OFFER_DRAW || status == GameStatus.OFFER_REVERT_MOVE) "bob" else null,
                currentSide = if (plies.size % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                sans = plies.joinToString(" ") { it.san },
                halfMoves = plies.size,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
                whitePlayerTime = whiteTime,
                blackPlayerTime = blackTime,
            )

        return game.copy(
            allMoves =
                plies.mapIndexed { index, ply ->
                    GameMove(
                        gameId = GAME,
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = ply.from,
                        toSquare = ply.to,
                        piece = ply.piece,
                        san = ply.san,
                        uci = ply.uci,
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

        /** The service's "now", injected so a boundary lands exactly on it. */
        private const val NOW = 1_790_000_000_000L

        private val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        private val BOB = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

        private val E4 = Ply("e2", "e4", 'P', "e4")

        /** 1.e4 e5: both have moved, white's clock runs. */
        private val OPENING = listOf(E4, Ply("e7", "e5", 'p', "e5"))

        /** 1.e4 d5 2.exd5 Qxd5: in crazyhouse each side holds a pawn. */
        private val EXCHANGED =
            listOf(E4, Ply("d7", "d5", 'p', "d5"), Ply("e4", "d5", 'P', "exd5"), Ply("d8", "d5", 'q', "Qxd5"))
    }
}
