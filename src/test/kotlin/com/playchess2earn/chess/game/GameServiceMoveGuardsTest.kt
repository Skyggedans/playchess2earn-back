package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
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
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Optional

/**
 * What a move is checked against before the board even looks at the piece.
 *
 * Membership in the game was the only identity check a move had: the side
 * it was played for came from the board, so either player could move for
 * the other. And the ply number the client sends (`n`) was stored and never
 * read, so a replayed frame — a duplicate landing in the moment between a
 * commit and the board cache catching up, or a frame from an earlier
 * position that has become legal again — was a real move. Both are refused
 * here, by name, before the board is touched. A move made over a standing
 * offer has always been accepted as the implicit decline; it now also
 * clears the offer it declines instead of leaving a phantom behind.
 */
class GameServiceMoveGuardsTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = object : LichessMapper() {},
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            ratingService = mock(RatingService::class.java),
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
        )

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    @BeforeEach
    fun stubInfrastructure() {
        // An empty board cache: the position is rebuilt from the game's SAN list.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(mock(StompGameDto::class.java))
    }

    @Test
    @GameRule("GR-INTER-10")
    fun `only the player whose turn it is may move`() {
        // A fresh board, white to move — and bob, who is black, sends white's opening.
        stub(bob, board(GameStatus.START))

        refusedWith(StompErrorCode.NOT_YOUR_TURN) { move("e2", "e4", number = 1) }
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    @GameRule("GR-INTER-11")
    fun `a move names its ply, and a ply the board is not at is refused`() {
        // After 1.e4 e5 the board is at ply 2 and expects ply 3 from white.
        stub(alice, board(GameStatus.PROGRESS, plies = listOf(e4, e5)))

        refusedWith(StompErrorCode.MOVE_OUT_OF_ORDER) { move("g1", "f3", number = 1) }
        refusedWith(StompErrorCode.MOVE_OUT_OF_ORDER) { move("g1", "f3", number = 4) }
        verify(self, never()).saveGame(nn(any(Game::class.java)))

        move("g1", "f3", number = 3)

        assertThat(savedGame().moves).hasSize(3)
    }

    @Test
    fun `a move that names no ply is taken as it comes`() {
        // Older clients send no `n` at all, which arrives as 0: not checked.
        stub(alice, board(GameStatus.PROGRESS, plies = listOf(e4, e5)))

        move("g1", "f3", number = 0)

        assertThat(savedGame().moves).hasSize(3)
    }

    @Test
    fun `a replayed frame is out of order before it is a missing piece`() {
        // A duplicate of white's first move lands after 1.e4 e5: e2 is empty, but
        // the ply says what it is, and "resync" is what the client must hear —
        // not "illegal move".
        stub(alice, board(GameStatus.PROGRESS, plies = listOf(e4, e5)))

        refusedWith(StompErrorCode.MOVE_OUT_OF_ORDER) { move("e2", "e4", number = 1) }
    }

    @ParameterizedTest
    @EnumSource(GameStatus::class, names = ["OFFER_DRAW", "OFFER_REVERT_MOVE"])
    @GameRule("GR-INTER-12")
    fun `a move made over a standing offer declines it`(offer: GameStatus) {
        // After 1.e4 e5 bob asked — for a draw, or for his move back; alice
        // answers with 2.Nf3.
        stub(alice, board(offer, offerNickname = "bob", plies = listOf(e4, e5)))

        move("g1", "f3", number = 3)

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.PROGRESS)
        assertThat(saved.offerNickname).isNull()
    }

    @Test
    @GameRule("GR-CLOCK-01")
    fun `a board taken back to nothing stays at START until black's first move`() {
        // 1.e4 taken back: REVERT_MOVE with no ply on the board. White's 1.d4
        // was coerced to PROGRESS like any move over a standing offer — and
        // PROGRESS is the status move() starts the clock on, so black's clock
        // ran before black had moved.
        stub(alice, board(GameStatus.REVERT_MOVE))

        move("d2", "d4", 1)

        assertThat(savedGame().status).isEqualTo(GameStatus.START)
    }

    @Test
    fun `black's first move is what starts the game`() {
        stub(bob, board(GameStatus.START, plies = listOf(e4)))

        move("e7", "e5", 2)

        assertThat(savedGame().status).isEqualTo(GameStatus.PROGRESS)
    }

    @Test
    fun `a server-side player moves as the user it is given, with no session to read`() {
        // A bot (EG-882) has no STOMP session: it plays as its seat's user.
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(GameStatus.START, plies = listOf(e4))))

        service.persistMoveAs(
            bob,
            GAME,
            StompGameMoveDto(fromSquare = "e7", toSquare = "e5", uci = "e7e5", time = 0L, number = 2, roundNumber = 1),
        )

        assertThat(savedGame().moves).hasSize(2)
        verify(userService, never()).getAuthenticatedUser(nn(any(Authentication::class.java)))
    }

    @Test
    fun `a server-side player is held to the turn and the ply like anyone`() {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(board(GameStatus.START, plies = listOf(e4))))

        refusedWith(StompErrorCode.NOT_YOUR_TURN) {
            service.persistMoveAs(alice, GAME, StompGameMoveDto(fromSquare = "d2", toSquare = "d4", uci = "d2d4", time = 0L, number = 2))
        }
        refusedWith(StompErrorCode.MOVE_OUT_OF_ORDER) {
            service.persistMoveAs(bob, GAME, StompGameMoveDto(fromSquare = "e7", toSquare = "e5", uci = "e7e5", time = 0L, number = 1))
        }
    }

    @Test
    fun `a server-side player answers an offer as the user it is given`() {
        // The bot declines the draw alice offered after 1.e4 e5.
        given(gameRepository.findById(GAME)).willReturn(
            Optional.of(board(GameStatus.OFFER_DRAW, offerNickname = "alice", plies = listOf(e4, e5))),
        )

        service.persistInteractionAs(
            bob,
            GAME,
            StompGameInteractionDto(action = GameAction.CANCEL, interaction = GameInteraction.DRAW, roundNumber = 1),
        )

        val saved = savedGame()
        assertThat(saved.status).isEqualTo(GameStatus.PROGRESS)
        assertThat(saved.offerNickname).isNull()
        verify(userService, never()).getAuthenticatedUser(nn(any(Authentication::class.java)))
    }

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
    ) {
        service.persistMove(
            authentication,
            GAME,
            StompGameMoveDto(fromSquare = from, toSquare = to, uci = from + to, time = 0L, number = number),
        )
    }

    private fun refusedWith(
        code: StompErrorCode,
        call: () -> Unit,
    ) = assertThatThrownBy(call)
        .isInstanceOfSatisfying(GameException::class.java) { assertThat(it.code).isEqualTo(code) }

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

    /** A casual untimed board, alice white and bob black, with [plies] already played. */
    private fun board(
        status: GameStatus,
        offerNickname: String? = null,
        plies: List<Ply> = emptyList(),
    ): Game {
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal.ZERO,
                        timeLimit = GameTimeLimit.UNLIMITED,
                        variant = GameVariant.CLASSIC,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = alice,
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.UNLIMITED,
                status = status,
                offerNickname = offerNickname,
                sans = plies.joinToString(" ") { it.san }.ifEmpty { null },
                halfMoves = plies.size,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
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
                        time = 0L,
                        whitePlayerTime = 0,
                        blackPlayerTime = 0,
                    )
                },
        )
    }

    companion object {
        private const val GAME = "g1"
    }
}
