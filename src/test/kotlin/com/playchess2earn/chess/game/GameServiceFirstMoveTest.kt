package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameCategory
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
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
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
import java.time.Instant
import java.util.Date
import java.util.Optional

/**
 * The first moves of a round with a clock are on a deadline of their own
 * (EG-492, owner decisions of 2026-10-01).
 *
 * The clock starts on black's first move, so until then a board in START ran no
 * clock at all: a player who stayed connected and never moved held both stakes
 * for up to a day, and the only way out was an abort that charged the player who
 * had been waiting. Now each side has [WINDOW] for its first move. When it passes
 * the round is voided — both stakes back, no rating, no score — and the player
 * who did not move pays the cancel penalty and takes the reputation hit. On an
 * arena board that player loses the pairing instead.
 */
class GameServiceFirstMoveTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val entityManager = mock(EntityManager::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository =
        mock(GameRepository::class.java).also {
            // The row's series score, which every save frames (EG-549).
            given(it.findSeriesScore(anyString())).willReturn(SeriesScoreCounters(0, 0))
        }
    private val moneyService = mock(MoneyService::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val reputationPort = mock(ReputationPort::class.java)
    private val userService = mock(UserService::class.java)
    private val runningGamesService = mock(RunningGamesService::class.java)
    private val maintenanceState = mock(MaintenanceStatePort::class.java)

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
            entityManager = entityManager,
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = mock(ApplicationEventPublisher::class.java),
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
            reputationPort = reputationPort,
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
            firstMove = GameFirstMoveProperties(timeout = WINDOW),
        )

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    @BeforeEach
    fun stubInfrastructure() {
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(redisTemplate.opsForValue()).willReturn(values)
        given(values.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(true)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(StompGameShortDto(id = GAME))
        given(moneyService.cancelReserve(GAME)).willReturn(true)
    }

    // ---- the deadline is set where a first move becomes due -------------------

    @Test
    fun `white's first move puts black's first move on a deadline`() {
        stubSender(alice, board(GameStatus.START))

        val before = System.currentTimeMillis()

        move("e2", "e4", 1)

        assertThat(savedGame().firstMoveDeadline?.time)
            .isBetween(before + WINDOW.toMillis(), System.currentTimeMillis() + WINDOW.toMillis())
    }

    @Test
    fun `black's first move takes the deadline off`() {
        stubSender(bob, board(GameStatus.START, plies = listOf(e4), deadline = Date()))

        move("e7", "e5", 2)

        assertThat(savedGame().firstMoveDeadline).isNull()
    }

    @Test
    fun `a board without a clock has no first-move deadline`() {
        stubSender(alice, board(GameStatus.START, timed = false))

        move("e2", "e4", 1)

        assertThat(savedGame().firstMoveDeadline).isNull()
    }

    @Test
    fun `a lobby's game with a clock starts with white's first move due`() {
        val before = System.currentTimeMillis()

        service.createGame(lobby(timed = true))

        assertThat(savedGame().firstMoveDeadline?.time)
            .isBetween(before + WINDOW.toMillis(), System.currentTimeMillis() + WINDOW.toMillis())
    }

    @Test
    fun `a lobby's game without a clock starts with no deadline`() {
        service.createGame(lobby(timed = false))

        assertThat(savedGame().firstMoveDeadline).isNull()
    }

    @Test
    fun `a takeback to before both sides had moved gives the side to move the whole window again`() {
        // After 1.e4 e5 bob asks for his move back and alice grants it: black
        // is to make a first move again, and no clock runs below two plies.
        stubSender(alice, board(GameStatus.OFFER_REVERT_MOVE, plies = listOf(e4, e5), offerNickname = "bob"))

        val before = System.currentTimeMillis()

        grantTakeback()

        assertThat(savedGame().firstMoveDeadline?.time)
            .isBetween(before + WINDOW.toMillis(), System.currentTimeMillis() + WINDOW.toMillis())
    }

    @Test
    fun `a takeback that leaves both sides' moves on the board puts no first move on a deadline`() {
        stubSender(alice, board(GameStatus.OFFER_REVERT_MOVE, plies = listOf(e4, e5, nf3), offerNickname = "bob"))

        grantTakeback()

        assertThat(savedGame().firstMoveDeadline).isNull()
    }

    // ---- when the deadline passes ---------------------------------------------

    @Test
    @GameRule("GR-CLOCK-07")
    fun `a first move not made in time voids the round, and the player who did not move pays`() {
        dueBoard(board(GameStatus.START, deadline = past()))

        service.checkFirstMoveDeadline(GAME)

        val voided = savedGame()

        assertThat(voided.status).isEqualTo(GameStatus.CANCEL)
        assertThat(voided.conclusionReason).isEqualTo(GameConclusionReason.NO_FIRST_MOVE)
        assertThat(voided.concludedBy).isEqualTo("alice")
        assertThat(voided.winnerSide).isNull()
        // Both stakes back, the penalty off the one who did not move, and
        // nothing rated.
        verify(moneyService).cancelReserve(GAME)
        verify(moneyService).chargeCancelPenalty(alice, GAME)
        verify(moneyService, never()).chargeCancelPenalty(bob, GAME)
        verify(reputationPort).recordLeftGame("alice", GAME)
        verifyNothingRated()
    }

    @Test
    fun `black's missed first move is black's to pay for`() {
        dueBoard(board(GameStatus.START, plies = listOf(e4), deadline = past()))

        service.checkFirstMoveDeadline(GAME)

        assertThat(savedGame().concludedBy).isEqualTo("bob")
        verify(moneyService).chargeCancelPenalty(bob, GAME)
        verify(moneyService, never()).chargeCancelPenalty(alice, GAME)
        verify(reputationPort).recordLeftGame("bob", GAME)
    }

    /**
     * A void moves both stakes and only then writes the absent player's users
     * row, with the reputation hit. A rating settlement of either player locks
     * their users row first and moves their money after. Taking that same lock
     * before any money moves keeps the two in one order: one waits for the
     * other instead of each holding what the other wants (EG-508).
     */
    @Test
    fun `a void locks both players before any money moves`() {
        dueBoard(board(GameStatus.START, deadline = past()))

        service.checkFirstMoveDeadline(GAME)

        val order = inOrder(ratingService, moneyService)

        order.verify(ratingService).lockPlayers(alice, bob)
        order.verify(moneyService).cancelReserve(GAME)
        order.verify(moneyService).chargeCancelPenalty(alice, GAME)
    }

    @Test
    @GameRule("GR-ROUND-10")
    fun `on an arena board the player who did not move loses the pairing`() {
        dueBoard(board(GameStatus.START, deadline = past(), type = GameType.TOURNAMENT))

        service.checkFirstMoveDeadline(GAME)

        val lost = savedGame()

        assertThat(lost.status).isEqualTo(GameStatus.FORFEIT)
        assertThat(lost.winnerSide).isEqualTo(GameSide.BLACK)
        assertThat(lost.conclusionReason).isEqualTo(GameConclusionReason.NO_FIRST_MOVE)
        // A forfeit names nobody, as on a disconnect: the winner says who lost.
        assertThat(lost.concludedBy).isNull()
        // No void and no cancel penalty: the arena scores the pairing. Nothing
        // was played, so nothing is rated either.
        verify(moneyService, never()).cancelReserve(anyString())
        verify(moneyService, never()).chargeCancelPenalty(nn(any(User::class.java)), anyString())
        verify(reputationPort).recordLeftGame("alice", GAME)
        verifyNothingRated()
    }

    @Test
    fun `behind the wall a first move is not missed - the window waits for the platform`() {
        // The wall has been up for 20 s of the window: there was nowhere to
        // move to. The deadline stands still with the clocks (EG-505), so the
        // sweep comes back when what was left of the window has run out after
        // the wall.
        val deadline = past()

        dueBoard(board(GameStatus.START, deadline = deadline))
        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(Duration.ofSeconds(20))

        service.checkFirstMoveDeadline(GAME)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(moneyService, reputationPort)
        verify(zSet).add(GameService.FIRST_MOVE_DEADLINES, GAME, (deadline.time + 20_000).toDouble())
    }

    @Test
    fun `after the wall a first move still not made is missed like any other, and paid for`() {
        // A wall touched the window, but less of it than the window is overdue:
        // the player had the whole window outside it. The outage exemption
        // EG-492 made is gone -- the window itself leaves the wall out now.
        dueBoard(board(GameStatus.START, deadline = Date(System.currentTimeMillis() - 10_000)))
        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(Duration.ofSeconds(5))
        given(maintenanceState.wasDownBetween(nn(any()), nn(any()))).willReturn(true)

        service.checkFirstMoveDeadline(GAME)

        val voided = savedGame()

        assertThat(voided.status).isEqualTo(GameStatus.CANCEL)
        assertThat(voided.concludedBy).isEqualTo("alice")
        verify(moneyService).chargeCancelPenalty(alice, GAME)
        verify(reputationPort).recordLeftGame("alice", GAME)
    }

    @Test
    fun `a maintenance history that cannot be read settles nothing`() {
        // Not knowing whether the platform was down is no ground to void a
        // round against a player. The sweep's guard logs it, and the next tick
        // asks again.
        dueBoard(board(GameStatus.START, deadline = past()))
        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willThrow(IllegalStateException("db away"))

        assertThatThrownBy { service.checkFirstMoveDeadline(GAME) }.isInstanceOf(IllegalStateException::class.java)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(moneyService, reputationPort)
    }

    @Test
    fun `the wall asked about is the one the window ran in`() {
        val deadline = past()

        dueBoard(board(GameStatus.START, deadline = deadline))

        service.checkFirstMoveDeadline(GAME)

        val from = ArgumentCaptor.forClass(Instant::class.java)

        verify(maintenanceState).downtimeBetween(nn(from.capture()), nn(any()))
        assertThat(from.value).isEqualTo(Instant.ofEpochMilli(deadline.time - WINDOW.toMillis()))
    }

    @Test
    fun `a deadline the board has since moved later settles nothing`() {
        dueBoard(board(GameStatus.START, plies = listOf(e4), deadline = Date(System.currentTimeMillis() + 20_000)))

        service.checkFirstMoveDeadline(GAME)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `a board past its first moves ignores an entry left behind`() {
        dueBoard(board(GameStatus.PROGRESS, plies = listOf(e4, e5), deadline = past()))

        service.checkFirstMoveDeadline(GAME)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verify(zSet).remove(GameService.FIRST_MOVE_DEADLINES, GAME)
    }

    @Test
    fun `a finished board ignores an entry left behind`() {
        dueBoard(board(GameStatus.RESIGN, deadline = past()))

        service.checkFirstMoveDeadline(GAME)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `the node that lost the claim leaves the board to the one that won it`() {
        dueBoard(board(GameStatus.START, deadline = past()))
        given(values.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(false)

        service.checkFirstMoveDeadline(GAME)

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `the first-move sweep claims a board for five seconds, not fifteen`() {
        dueBoard(board(GameStatus.START, deadline = past()))

        inTransaction { service.checkFirstMoveDeadline(GAME) }

        verify(values).setIfAbsent("first_move_check_lock::$GAME", "1", Duration.ofSeconds(5))
    }

    @Test
    fun `a void that rolled back lets its claim go, so the next tick on any replica retries it`() {
        dueBoard(board(GameStatus.START, deadline = past()))
        given(self.saveGame(nn(any(Game::class.java)))).willThrow(IllegalStateException("games row moved"))

        inTransaction {
            assertThatThrownBy { service.checkFirstMoveDeadline(GAME) }.isInstanceOf(IllegalStateException::class.java)

            complete(TransactionSynchronization.STATUS_ROLLED_BACK)
        }

        verify(redisTemplate).delete("first_move_check_lock::$GAME")
    }

    @Test
    fun `a void that committed keeps its claim until the deadline it settled is gone`() {
        dueBoard(board(GameStatus.START, deadline = past()))

        inTransaction {
            service.checkFirstMoveDeadline(GAME)

            complete(TransactionSynchronization.STATUS_COMMITTED)
        }

        verify(self).saveGame(nn(any(Game::class.java)))
        verify(redisTemplate, never()).delete("first_move_check_lock::$GAME")
    }

    // ---- the save keeps the deadline and its index honest ---------------------

    @Test
    fun `a board that is finished or past its first moves is saved with no deadline`() {
        given(gameMapper.mapToStompDto(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        service.saveGame(board(GameStatus.RESIGN, deadline = past()))
        service.saveGame(board(GameStatus.PROGRESS, plies = listOf(e4, e5), deadline = past()))

        val persisted = ArgumentCaptor.forClass(Game::class.java)

        verify(entityManager, org.mockito.Mockito.times(2)).persist(nn(persisted.capture()))
        assertThat(persisted.allValues.map { it.firstMoveDeadline }).containsOnlyNulls()
        verify(zSet, org.mockito.Mockito.times(2)).remove(GameService.FIRST_MOVE_DEADLINES, GAME)
    }

    @Test
    fun `a live deadline is indexed for the sweep`() {
        given(gameMapper.mapToStompDto(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))

        val deadline = Date(System.currentTimeMillis() + 30_000)

        service.saveGame(board(GameStatus.START, deadline = deadline))

        verify(zSet).add(GameService.FIRST_MOVE_DEADLINES, GAME, deadline.time.toDouble())
    }

    // ---- fixtures ---------------------------------------------------------------

    private fun past() = Date(System.currentTimeMillis() - 1_000)

    private fun stubSender(
        sender: User,
        game: Game,
    ) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game))
    }

    private fun dueBoard(game: Game) {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game))
    }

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

    private fun move(
        from: String,
        to: String,
        number: Int,
    ) {
        service.persistMove(
            authentication,
            GAME,
            StompGameMoveDto(fromSquare = from, toSquare = to, uci = from + to, time = 0L, number = number),
        )
    }

    private fun grantTakeback() {
        service.persistInteraction(
            authentication,
            GAME,
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.REVERT_MOVE),
        )
    }

    private fun verifyNothingRated() {
        verify(ratingService, never()).settle(
            nn(any(User::class.java)),
            nn(any(User::class.java)),
            nn(any(GameCategory::class.java)),
            anyDouble(),
            anyString(),
        )
    }

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self).saveGame(nn(saved.capture()))

        return saved.value
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private data class Ply(
        val from: String,
        val to: String,
        val piece: Char,
        val san: String,
    )

    private val e4 = Ply("e2", "e4", 'P', "e4")
    private val e5 = Ply("e7", "e5", 'P', "e5")
    private val nf3 = Ply("g1", "f3", 'N', "Nf3")

    private fun lobby(
        timed: Boolean = true,
        type: GameType = GameType.PUBLIC,
    ) = LobbyGame(
        id = GAME,
        bet = BigDecimal("10"),
        timeLimit = if (timed) GameTimeLimit.LIMITED else GameTimeLimit.UNLIMITED,
        time = 180_000,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        creatorNickname = "alice",
        type = type,
        creator = alice,
        whitePlayer = alice,
        blackPlayer = bob,
    )

    /** A staked board, alice white and bob black, with [plies] already played. */
    private fun board(
        status: GameStatus,
        plies: List<Ply> = emptyList(),
        deadline: Date? = null,
        timed: Boolean = true,
        type: GameType = GameType.PUBLIC,
        offerNickname: String? = null,
    ): Game {
        val game =
            Game(
                id = GAME,
                lobby = lobby(timed, type),
                allMoves = emptyList(),
                timeLimit = if (timed) GameTimeLimit.LIMITED else GameTimeLimit.UNLIMITED,
                status = status,
                currentSide = if (plies.size % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                sans = plies.joinToString(" ") { it.san }.ifEmpty { null },
                halfMoves = plies.size,
                offerNickname = offerNickname,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
                whitePlayerTime = 180_000,
                blackPlayerTime = 180_000,
                firstMoveDeadline = deadline,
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
                        uci = ply.from + ply.to,
                        side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                        // Played just now. A ply stamped 1970 is a flag that
                        // fell long ago, and any command after the flag
                        // settles it first (GR-CLOCK-11).
                        time = System.currentTimeMillis(),
                        whitePlayerTime = 180_000,
                        blackPlayerTime = 180_000,
                    )
                },
        )
    }

    companion object {
        private const val GAME = "g1"
        private val WINDOW: Duration = Duration.ofSeconds(30)
    }
}
