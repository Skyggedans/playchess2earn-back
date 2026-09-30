package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.config.JacksonMapper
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
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.clearInvocations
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
import java.util.stream.Stream

/**
 * A crazyhouse drop, played through the move channel.
 *
 * The variant was offered in the lobby, but nothing ever called the board's
 * drop: once a piece was captured the side holding it had no way to put it
 * back, and a player whose only legal moves were drops lost on time (EG-464).
 * A drop names itself by its UCI, `P@e3` — the one field no move has ever
 * sent in that shape — and is refused, like any move, before anything is
 * written when the rules do not allow it. The board here is scalachess's own,
 * rebuilt from the game's SAN record as it is whenever the cache is cold.
 */
class GameServiceDropTest {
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
            fairPlayRefundRepository = mock(FairPlayRefundRepository::class.java),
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

    /** The frame a stored move becomes: the real mapper, serialised as the wire does. */
    private val gameMoveMapper = GameMoveMapperImpl()
    private val wire = JacksonMapper().mapper()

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
    @GameRule("GR-DROP-03")
    fun `a drop is played, recorded and framed the way scalachess writes it`() {
        // 1.e4 d5 2.exd5 Qxd5 — each side holds the pawn it took — and white
        // puts theirs back on e3: the line EG-464 was filed with.
        stub(ALICE, board(plies = EG_464))

        drop("P@e3", number = 5)

        val saved = savedGame()

        assertThat(saved.fen).isEqualTo("rnb1kbnr/ppp1pppp/8/3q4/8/4P3/PPPP1PPP/RNBQKBNR/p b KQkq - 0 3")
        assertThat(saved.sans).isEqualTo("e4 d5 exd5 Qxd5 P@e3")
        assertThat(saved.currentSide).isEqualTo(GameSide.BLACK)

        val row = saved.moves.last()

        assertThat(row.number).isEqualTo(5)
        assertThat(row.side).isEqualTo(GameSide.WHITE)
        assertThat(row.isDrop).isTrue()
        assertThat(row.fromSquare).isNull()
        assertThat(row.toSquare).isEqualTo("e3")
        assertThat(row.piece).isEqualTo('P')
        assertThat(row.uci).isEqualTo("P@e3")
        assertThat(row.san).isEqualTo("P@e3")

        // What every frame's `lm` (and a snapshot's `m`) carries for it: no
        // origin square at all — a client that reads `f` as a square finds
        // nothing to misread.
        val frame = wire.readTree(wire.writeValueAsString(gameMoveMapper.mapToStompDto(row)))

        assertThat(frame.has("f")).isFalse()
        assertThat(frame["t"].asText()).isEqualTo("e3")
        assertThat(frame["u"].asText()).isEqualTo("P@e3")
        assertThat(frame["s"].asText()).isEqualTo("P@e3")
        assertThat(frame["d"].asBoolean()).isTrue()
        assertThat(frame["n"].asInt()).isEqualTo(5)

        // The record alone rebuilds the board: black's answer — a drop of the
        // pawn black took — is played on the position the SAN list, drop
        // included, puts back together, and is stored in black's letter case.
        clearInvocations(self)
        stub(BOB, saved)

        drop("P@e4", number = 6)

        val answered = savedGame()

        assertThat(answered.fen).isEqualTo("rnb1kbnr/ppp1pppp/8/3q4/4p3/4P3/PPPP1PPP/RNBQKBNR/ w KQkq - 0 4")
        assertThat(answered.moves.last().piece).isEqualTo('p')
        assertThat(answered.moves.last().side).isEqualTo(GameSide.BLACK)
    }

    @Test
    @GameRule("GR-DROP-01")
    fun `a drop on a board that is not crazyhouse is refused before anything is written`() {
        // The same position on a classic board: the pawn white took is gone.
        stub(ALICE, board(plies = EG_464, variant = GameVariant.CLASSIC))

        refusedWith(StompErrorCode.MOVE_NOT_VALID) { drop("P@e3", number = 5) }
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("illegalDrops")
    @GameRule("GR-DROP-02")
    fun `a drop the rules do not allow is refused before anything is written`(
        case: String,
        plies: List<Ply>,
        uci: String,
        to: String,
    ) {
        stub(ALICE, board(plies = plies))

        refusedWith(StompErrorCode.MOVE_NOT_VALID) { drop(uci, number = plies.size + 1, to = to) }
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    @Test
    fun `a drop that answers a check is played`() {
        // 3.Nc3 Qe5+: white is in check on the open e-file, holds a pawn, and
        // blocks with it.
        stub(ALICE, board(plies = IN_CHECK))

        drop("P@e2", number = 7)

        val saved = savedGame()

        assertThat(saved.fen).isEqualTo("rnb1kbnr/ppp1pppp/8/4q3/8/2N5/PPPPPPPP/R1BQKBNR/p b KQkq - 0 4")
        assertThat(saved.status).isEqualTo(GameStatus.PROGRESS)
    }

    @Test
    @GameRule("GR-DROP-07")
    fun `a drop that mates ends the round as checkmate`() {
        // 1.e4 f5 2.exf5 a6 3.Bc4 b6: f7 is empty and covered by the bishop,
        // and white holds the f-pawn it took. 4.P@f7# — a pawn's check cannot
        // be blocked, and the king cannot take a defended pawn.
        stub(ALICE, board(plies = listOf(e4, f5, exf5, a6, bc4, b6)))

        drop("P@f7", number = 7)

        val saved = savedGame()

        assertThat(saved.status).isEqualTo(GameStatus.FINISH)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.CHECKMATE)
        assertThat(saved.winnerSide).isEqualTo(GameSide.WHITE)
        assertThat(saved.moves.last().san).isEqualTo("P@f7#")
    }

    @Test
    @GameRule("GR-DROP-08")
    fun `a granted takeback of a drop puts the piece back in the hand`() {
        // Alice dropped her pawn on e3 and asks for it back; bob grants it.
        stub(BOB, board(plies = EG_464 + pawnDropE3, takebackAskedBy = "alice"))

        service.persistInteraction(
            authentication,
            GAME,
            StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.REVERT_MOVE),
        )

        val saved = savedGame()

        assertThat(saved.fen).isEqualTo("rnb1kbnr/ppp1pppp/8/3q4/8/8/PPPP1PPP/RNBQKBNR/Pp w KQkq - 0 3")
        assertThat(saved.sans).isEqualTo("e4 d5 exd5 Qxd5")
        assertThat(saved.moves).hasSize(4)
        assertThat(saved.currentSide).isEqualTo(GameSide.WHITE)
    }

    @Test
    @GameRule("GR-DROP-05")
    fun `a captured piece changes hands, and a promoted one comes back as a pawn`() {
        // 3.P@d7+ Kd8 4.dxc8=Q+: the dropped pawn takes the bishop and becomes
        // a queen. 4…Kxc8 takes the queen — into black's hand as a pawn, next
        // to the one black took on d5; white holds the bishop.
        stub(BOB, board(plies = EG_464 + listOf(pawnDropD7, kd8, dxc8q)))

        move("d8", "c8", number = 8)

        assertThat(savedGame().fen).isEqualTo("rnk2bnr/ppp1pppp/8/3q4/8/8/PPPP1PPP/RNBQKBNR/Bpp w KQ - 0 5")
    }

    @Test
    fun `a drop is on the clock like any move`() {
        // A timed board after the fourth ply, the last of it ten seconds ago:
        // white's clock pays for those ten seconds and earns the increment.
        stub(ALICE, board(plies = EG_464, timed = true, lastPlyAgoMs = 10_000))

        drop("P@e3", number = 5)

        assertThat(savedGame().whitePlayerTime).isBetween(51_500, 52_000)
    }

    @Test
    fun `a move that names no square to move from is refused, not crashed on`() {
        stub(ALICE, board(plies = EG_464))

        refusedWith(StompErrorCode.MOVE_NOT_VALID) {
            service.persistMove(
                authentication,
                GAME,
                StompGameMoveDto(fromSquare = null, toSquare = "e3", uci = "", time = 0L, number = 5),
            )
        }
        verify(self, never()).saveGame(nn(any(Game::class.java)))
    }

    private fun stub(
        sender: User,
        game: Game,
    ) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game))
    }

    private fun drop(
        uci: String,
        number: Int,
        to: String = uci.substringAfter('@'),
    ) {
        service.persistMove(
            authentication,
            GAME,
            StompGameMoveDto(fromSquare = null, toSquare = to, uci = uci, time = 0L, number = number),
        )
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

    /** A ply of the record: [from] is null for a drop, as the move channel stores it. */
    data class Ply(
        val from: String?,
        val to: String,
        val piece: Char,
        val san: String,
        val uci: String = from + to,
    )

    /** A board alice (white) and bob (black) are playing, [plies] already on it. */
    private fun board(
        plies: List<Ply>,
        variant: GameVariant = GameVariant.CRAZY_HOUSE,
        timed: Boolean = false,
        lastPlyAgoMs: Long = 0,
        takebackAskedBy: String? = null,
    ): Game {
        val timeLimit = if (timed) GameTimeLimit.LIMITED else GameTimeLimit.UNLIMITED
        val lastPlyAt = System.currentTimeMillis() - lastPlyAgoMs
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal.ZERO,
                        timeLimit = timeLimit,
                        time = if (timed) 60_000 else 0,
                        timeIncrement = if (timed) 2_000 else 0,
                        variant = variant,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = ALICE,
                    ),
                allMoves = emptyList(),
                timeLimit = timeLimit,
                status =
                    when {
                        takebackAskedBy != null -> GameStatus.OFFER_REVERT_MOVE
                        plies.size >= 2 -> GameStatus.PROGRESS
                        else -> GameStatus.START
                    },
                offerNickname = takebackAskedBy,
                sans = plies.joinToString(" ") { it.san }.ifEmpty { null },
                halfMoves = plies.size,
                whitePlayerTime = if (timed) 60_000 else 0,
                blackPlayerTime = if (timed) 60_000 else 0,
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
                        uci = ply.uci,
                        isDrop = if (ply.from == null) true else null,
                        side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                        time = if (index == plies.lastIndex) lastPlyAt else lastPlyAt - 1_000,
                        whitePlayerTime = game.whitePlayerTime,
                        blackPlayerTime = game.blackPlayerTime,
                    )
                },
        )
    }

    companion object {
        private const val GAME = "g1"

        private val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        private val BOB = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

        private val e4 = Ply("e2", "e4", 'P', "e4")
        private val d5 = Ply("d7", "d5", 'p', "d5")
        private val exd5 = Ply("e4", "d5", 'P', "exd5")
        private val qxd5 = Ply("d8", "d5", 'q', "Qxd5")
        private val nc3 = Ply("b1", "c3", 'N', "Nc3")
        private val qe5 = Ply("d5", "e5", 'q', "Qe5+")
        private val qa5 = Ply("d5", "a5", 'q', "Qa5")
        private val f5 = Ply("f7", "f5", 'p', "f5")
        private val exf5 = Ply("e4", "f5", 'P', "exf5")
        private val a6 = Ply("a7", "a6", 'p', "a6")
        private val bc4 = Ply("f1", "c4", 'B', "Bc4")
        private val b6 = Ply("b7", "b6", 'p', "b6")

        private val pawnDropE3 = listOf(Ply(null, "e3", 'P', "P@e3", uci = "P@e3"))
        private val pawnDropD7 = Ply(null, "d7", 'P', "P@d7+", uci = "P@d7")
        private val kd8 = Ply("e8", "d8", 'k', "Kd8")
        private val dxc8q = Ply("d7", "c8", 'P', "dxc8=Q+", uci = "d7c8q")

        /** After 2…Qxd5: white holds a pawn, and so does black. */
        private val EG_464 = listOf(e4, d5, exd5, qxd5)

        /** After 3…Qe5+: white, holding a pawn, is in check on the e-file. */
        private val IN_CHECK = EG_464 + listOf(nc3, qe5)

        @JvmStatic
        fun illegalDrops(): Stream<Arguments> =
            Stream.of(
                Arguments.of("a piece that is not in hand", EG_464, "N@f3", "f3"),
                Arguments.of("a pawn on the last rank", EG_464, "P@d8", "d8"),
                Arguments.of("a pawn on the first rank", EG_464 + listOf(nc3, qa5), "P@b1", "b1"),
                Arguments.of("an occupied square", EG_464, "P@d2", "d2"),
                Arguments.of("a drop that leaves the king in check", IN_CHECK, "P@a3", "a3"),
                Arguments.of("a king, which is never in hand", EG_464, "K@e3", "e3"),
                Arguments.of("scalachess's notation only: an upper-case letter", EG_464, "p@e3", "e3"),
                Arguments.of("a square the uci does not name", EG_464, "P@e3", "e4"),
            )
    }
}
