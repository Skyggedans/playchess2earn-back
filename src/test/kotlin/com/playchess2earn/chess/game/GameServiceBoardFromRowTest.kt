package com.playchess2earn.chess.game

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.GameService.LichessCacheEntry
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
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
import com.playchess2earn.scalachesswrapper.LichessGame
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.slf4j.LoggerFactory
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.cache.concurrent.ConcurrentMapCache
import org.springframework.cache.transaction.TransactionAwareCacheDecorator
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.Optional
import java.util.stream.Stream

/**
 * A move is judged on the saved game's position, not on the board cache
 * (EG-542).
 *
 * The cache is written after a commit -- by the move once its row is saved,
 * by a takeback once it commits -- and a write that fails there is only
 * logged, or is lost. The cache then keeps a position the row has left, and
 * the next move whose ply number matched the row was judged on it: whose turn
 * it is, whether it is legal, and the SAN, FEN and SAN record written from it
 * -- the record and the position disagreeing again, as in EG-539. The board
 * is the row's, replayed from its plies; a cache that disagrees is counted
 * and logged, and written again from the row once the move is played.
 *
 * Chess960 is replayed from the round's own start: the wrapper's board for
 * that variant draws another back rank every time it is built.
 *
 * The board cache is what production runs, transaction-aware, and the move's
 * transaction is Spring's own over no resource, as in GameServiceTakebackTest.
 */
class GameServiceBoardFromRowTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val boardCache = TransactionAwareCacheDecorator(ConcurrentMapCache(BOARD_CACHE))
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val registry = SimpleMeterRegistry()

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val self = mock(GameService::class.java)
    private val aliceSends = mock(Authentication::class.java)
    private val bobSends = mock(Authentication::class.java)

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(GameBoardMetrics::class.java) as Logger

    private val transactions =
        TransactionTemplate(
            object : AbstractPlatformTransactionManager() {
                override fun doGetTransaction(): Any = Any()

                override fun doBegin(
                    transaction: Any,
                    definition: TransactionDefinition,
                ) = Unit

                override fun doCommit(status: DefaultTransactionStatus) = Unit

                override fun doRollback(status: DefaultTransactionStatus) = Unit
            },
        )

    private val service =
        GameService(
            cacheManager = cacheManager,
            entityManager = mock(EntityManager::class.java),
            gameMapper = gameMapper,
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = gameRoundRepository,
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
            now = { NOW },
            boardMetrics = GameBoardMetrics(registry),
        )

    @BeforeEach
    fun stubInfrastructure() {
        appender.start()
        logger.addAppender(appender)

        given(userService.getAuthenticatedUser(aliceSends)).willReturn(ALICE)
        given(userService.getAuthenticatedUser(bobSends)).willReturn(BOB)
        // An empty board cache unless a test fills it.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        given(cacheManager.getCache(BOARD_CACHE)).willReturn(boardCache)

        @Suppress("UNCHECKED_CAST")
        val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(StompGameDto(id = GAME))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(StompGameShortDto(id = GAME))
        // The move's transaction, as the proxy runs it, commits.
        given(self.persistMove(nn(any()), anyString(), nn(any()))).willAnswer {
            transactions.execute { _ -> service.persistMove(it.getArgument(0), it.getArgument(1), it.getArgument(2)) }
        }
    }

    @AfterEach
    fun detach() {
        logger.detachAppender(appender)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("staleCaches")
    @GameRule("GR-INTER-20")
    fun `a board cache behind the row or ahead of it does not decide the move`(
        case: String,
        row: List<Ply>,
        cached: List<String>,
        move: Ply,
        reason: BoardDesync,
    ) {
        stub(board(row))
        cacheHolds(cached)

        play(if (row.size % 2 == 0) aliceSends else bobSends, move, number = row.size + 1)

        val sans = (row + move).map { it.san }
        val saved = savedGame()

        assertThat(saved.sans).isEqualTo(sans.joinToString(" "))
        assertThat(saved.fen).isEqualTo(positionAfter(sans))
        assertThat(saved.halfMoves).isEqualTo(row.size + 1)
        assertThat(saved.currentSide).isEqualTo(if (row.size % 2 == 0) GameSide.BLACK else GameSide.WHITE)
        assertThat(saved.moves.maxBy { it.number }.number).isEqualTo(row.size + 1)
        assertThat(saved.moves.maxBy { it.number }.san).isEqualTo(move.san)

        assertThat(desyncs(reason)).isEqualTo(1.0)
        assertThat(BoardDesync.entries.filter { it != reason }.map { desyncs(it) }).containsOnly(0.0)
        assertThat(warnings()).singleElement().asString().contains(GAME)
        // Written again from the row's board once the move was played.
        assertThat(cachedSans()).containsExactlyElementsOf(sans)
    }

    @Test
    fun `a board cache at the same ply with another move does not decide the move`() {
        // The row has 2.Nf3, the cache 2.Nc3: black's 2...Nc6 is legal on both,
        // and was recorded after the wrong one.
        stub(board(listOf(e4, e5, nf3)))
        cacheHolds(listOf("e4", "e5", "Nc3"))

        play(bobSends, nc6, number = 4)

        val saved = savedGame()

        assertThat(saved.sans).isEqualTo("e4 e5 Nf3 Nc6")
        assertThat(saved.fen).isEqualTo(positionAfter(listOf("e4", "e5", "Nf3", "Nc6")))
        assertThat(desyncs(BoardDesync.CACHE_DIVERGED)).isEqualTo(1.0)
        assertThat(warnings()).singleElement().asString().contains(GAME)
        assertThat(cachedSans()).containsExactly("e4", "e5", "Nf3", "Nc6")
    }

    @Test
    fun `with no board cache the row decides, and nothing is counted`() {
        // A cold cache -- a correspondence board a day later, a Redis restart
        // -- is not a desync: there was nothing to disagree with.
        stub(board(listOf(e4, e5, nf3)))

        play(bobSends, nc6, number = 4)

        assertThat(savedGame().sans).isEqualTo("e4 e5 Nf3 Nc6")
        assertThat(BoardDesync.entries.map { desyncs(it) }).containsOnly(0.0)
        assertThat(warnings()).isEmpty()
        assertThat(cachedSans()).containsExactly("e4", "e5", "Nf3", "Nc6")
    }

    @Test
    fun `a board cache that matches the row is no desync`() {
        stub(board(listOf(e4, e5, nf3)))
        cacheHolds(listOf("e4", "e5", "Nf3"))

        play(bobSends, nc6, number = 4)

        assertThat(savedGame().sans).isEqualTo("e4 e5 Nf3 Nc6")
        assertThat(BoardDesync.entries.map { desyncs(it) }).containsOnly(0.0)
        assertThat(warnings()).isEmpty()
    }

    @Test
    fun `a record whose SANs disagree with its move rows is judged on the rows`() {
        // U54vb7ZK's shape (EG-541): three move rows, a SAN record of two. The
        // cache is cold, so the record used to rebuild the board -- white on
        // move -- and black's reply was refused as out of turn.
        stub(board(listOf(e4, e5, nf3), sans = "e4 e5"))

        play(bobSends, nc6, number = 4)

        val saved = savedGame()

        assertThat(saved.sans).isEqualTo("e4 e5 Nf3 Nc6")
        assertThat(saved.fen).isEqualTo(positionAfter(listOf("e4", "e5", "Nf3", "Nc6")))
        assertThat(desyncs(BoardDesync.RECORD_DIVERGED)).isEqualTo(1.0)
        assertThat(warnings()).singleElement().asString().contains(GAME)
    }

    @Test
    fun `a row that does not replay refuses the move, and never plays it on the start position`() {
        // 1...Ke7 cannot be played: the wrapper's replay stops there and hands
        // back the start position, at ply 0 -- where white's 2.d4 is legal.
        stub(board(listOf(e4, Ply("e8", "e7", 'k', "Ke7"))))

        refusedWith(StompErrorCode.BOARD_NOT_REPLAYABLE) { play(aliceSends, d4, number = 3) }

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        assertThat(registry.get(GameBoardMetrics.UNREPLAYABLE_METER).counter().count()).isEqualTo(1.0)
        assertThat(errors()).singleElement().asString().contains(GAME)
    }

    @Test
    fun `a crazyhouse board behind the row is rebuilt with its drops`() {
        // White dropped a pawn on e3; the cache kept the position before it.
        stub(board(EG_464 + pawnDropE3, variant = GameVariant.CRAZY_HOUSE))
        cacheHolds(EG_464.map { it.san }, variant = "crazyhouse")

        play(bobSends, Ply(null, "e4", 'p', "P@e4", uci = "P@e4"), number = 6)

        val saved = savedGame()

        assertThat(saved.fen).isEqualTo("rnb1kbnr/ppp1pppp/8/3q4/4p3/4P3/PPPP1PPP/RNBQKBNR/ w KQkq - 0 4")
        assertThat(saved.sans).isEqualTo("e4 d5 exd5 Qxd5 P@e3 P@e4")
        assertThat(saved.moves.maxBy { it.number }.piece).isEqualTo('p')
        assertThat(saved.moves.maxBy { it.number }.isDrop).isTrue()
        assertThat(desyncs(BoardDesync.CACHE_BEHIND)).isEqualTo(1.0)
    }

    @Test
    fun `a Chess960 move is judged on the back rank the round was drawn with`() {
        // The cache matches the row -- as it does on every ordinary move -- and
        // still rebuilt the board on a back rank drawn afresh.
        stub(board(CHESS_960_PLIES, variant = GameVariant.CHESS_960, fen = AFTER_960_PLIES))
        roundStartsAt(START_960)
        cacheHolds(CHESS_960_PLIES.map { it.san }, variant = "chess960")

        play(bobSends, Ply("f8", "g6", 'n', "Ng6"), number = 4)

        val saved = savedGame()

        assertThat(saved.fen).isEqualTo("bqrkr2b/pppppppp/5nn1/8/8/5NN1/PPPPPPPP/BQRKR2B w KQkq - 4 3")
        assertThat(saved.sans).isEqualTo("Nf3 Nf6 Ng3 Ng6")
        assertThat(saved.halfMoves).isEqualTo(4)
        assertThat(BoardDesync.entries.map { desyncs(it) }).containsOnly(0.0)
    }

    @Test
    fun `a Chess960 round's first move is judged on the game's own position`() {
        // No round row read yet: at ply 0 the game's position is the round's start.
        stub(board(emptyList(), variant = GameVariant.CHESS_960, fen = START_960))

        play(aliceSends, Ply("g1", "f3", 'N', "Nf3"), number = 1)

        assertThat(savedGame().fen).isEqualTo("bqrkrnnb/pppppppp/8/8/8/5N2/PPPPPPPP/BQRKRN1B b KQkq - 1 1")
    }

    @Test
    fun `a Chess960 round that recorded no start refuses the move rather than guess one`() {
        // Rounds begun before start_fen was written (EG-463): the back rank they
        // were drawn with is nowhere.
        stub(board(CHESS_960_PLIES, variant = GameVariant.CHESS_960, fen = AFTER_960_PLIES))

        refusedWith(StompErrorCode.BOARD_NOT_REPLAYABLE) { play(bobSends, Ply("f8", "g6", 'n', "Ng6"), number = 4) }

        verify(self, never()).saveGame(nn(any(Game::class.java)))
        assertThat(registry.get(GameBoardMetrics.UNREPLAYABLE_METER).counter().count()).isEqualTo(1.0)
    }

    @Test
    fun `a Chess960 takeback rewinds to the position the round was drawn with`() {
        // 1.Nf3 Nf6: bob asks for 1...Nf6 back and alice grants it.
        val plies = CHESS_960_PLIES.take(2)

        stub(board(plies, variant = GameVariant.CHESS_960, takebackAskedBy = "bob"))
        roundStartsAt(START_960)

        transactions.executeWithoutResult {
            service.persistInteraction(
                aliceSends,
                GAME,
                StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.REVERT_MOVE),
            )
        }

        val saved = savedGame()

        assertThat(saved.fen).isEqualTo("bqrkrnnb/pppppppp/8/8/8/5N2/PPPPPPPP/BQRKRN1B b KQkq - 1 1")
        assertThat(saved.sans).isEqualTo("Nf3")
        assertThat(saved.currentSide).isEqualTo(GameSide.BLACK)
    }

    private fun stub(game: Game) {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game))
    }

    private fun roundStartsAt(fen: String) {
        val round = GameRound(gameId = GAME, number = 1, game = mock(Game::class.java), status = GameStatus.PROGRESS)

        round.startFen = fen
        given(gameRoundRepository.findByGameIdAndNumber(GAME, 1)).willReturn(round)
    }

    private fun play(
        sender: Authentication,
        ply: Ply,
        number: Int,
    ) = service.move(
        sender,
        GAME,
        StompGameMoveDto(fromSquare = ply.from, toSquare = ply.to, uci = ply.uci, time = 0L, number = number),
    )

    private fun refusedWith(
        code: StompErrorCode,
        call: () -> Unit,
    ) = assertThatThrownBy(call)
        .isInstanceOfSatisfying(GameException::class.java) { assertThat(it.code).isEqualTo(code) }

    /** Fills the board cache outside any transaction, so it lands at once. */
    private fun cacheHolds(
        sans: List<String>,
        variant: String = "standard",
    ) = boardCache.put(GAME, LichessCacheEntry(variant = variant, sans = sans))

    private fun cachedSans(): List<String>? = boardCache.get(GAME, LichessCacheEntry::class.java)?.sans

    private fun positionAfter(sans: List<String>): String = LichessGame.create("standard", sans).fen

    private fun desyncs(reason: BoardDesync): Double =
        registry
            .get(GameBoardMetrics.DESYNC_METER)
            .tag("reason", reason.tag)
            .counter()
            .count()

    private fun warnings() = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    private fun errors() = appender.list.filter { it.level == Level.ERROR }.map { it.formattedMessage }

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

    /**
     * An untimed board alice (white) and bob (black) are playing, [plies]
     * already on it as move rows -- each a second after the last -- and [sans]
     * as its SAN record, the rows' own unless a test says otherwise.
     */
    private fun board(
        plies: List<Ply>,
        variant: GameVariant = GameVariant.CLASSIC,
        sans: String? = plies.joinToString(" ") { it.san }.ifEmpty { null },
        fen: String? = null,
        takebackAskedBy: String? = null,
    ): Game {
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal.ZERO,
                        timeLimit = GameTimeLimit.UNLIMITED,
                        variant = variant,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = ALICE,
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.UNLIMITED,
                status =
                    when {
                        takebackAskedBy != null -> GameStatus.OFFER_REVERT_MOVE
                        plies.size >= 2 -> GameStatus.PROGRESS
                        else -> GameStatus.START
                    },
                offerNickname = takebackAskedBy,
                fen = fen,
                sans = sans,
                halfMoves = plies.size,
                currentSide = if (plies.size % 2 == 0) GameSide.WHITE else GameSide.BLACK,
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
                        time = NOW - 1_000L * (plies.size - index),
                        whitePlayerTime = 0,
                        blackPlayerTime = 0,
                    )
                },
        )
    }

    companion object {
        private const val GAME = "g1"
        private const val BOARD_CACHE = "lichess_cache"
        private const val NOW = 1_800_000_000_000L

        private val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        private val BOB = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

        private val e4 = Ply("e2", "e4", 'P', "e4")
        private val e5 = Ply("e7", "e5", 'p', "e5")
        private val nf3 = Ply("g1", "f3", 'N', "Nf3")
        private val nc6 = Ply("b8", "c6", 'n', "Nc6")
        private val bb5 = Ply("f1", "b5", 'B', "Bb5")
        private val d4 = Ply("d2", "d4", 'P', "d4")

        private val d5 = Ply("d7", "d5", 'p', "d5")
        private val exd5 = Ply("e4", "d5", 'P', "exd5")
        private val qxd5 = Ply("d8", "d5", 'q', "Qxd5")
        private val pawnDropE3 = Ply(null, "e3", 'P', "P@e3", uci = "P@e3")

        /** After 2…Qxd5: white holds a pawn, and so does black. */
        private val EG_464 = listOf(e4, d5, exd5, qxd5)

        /** A back rank the shuffle can draw: knights on f and g, so 1.Nf3 Nf6 2.Ng3 is legal. */
        private const val START_960 = "bqrkrnnb/pppppppp/8/8/8/8/PPPPPPPP/BQRKRNNB w KQkq - 0 1"
        private const val AFTER_960_PLIES = "bqrkrn1b/pppppppp/5n2/8/8/5NN1/PPPPPPPP/BQRKR2B b KQkq - 3 2"

        private val CHESS_960_PLIES =
            listOf(
                Ply("g1", "f3", 'N', "Nf3"),
                Ply("g8", "f6", 'n', "Nf6"),
                Ply("f1", "g3", 'N', "Ng3"),
            )

        @JvmStatic
        fun staleCaches(): Stream<Arguments> =
            Stream.of(
                // The other side on move: the reply was refused as out of turn.
                Arguments.of("a ply behind", listOf(e4, e5, nf3), listOf("e4", "e5"), nc6, BoardDesync.CACHE_BEHIND),
                // The same side on move, on an older position: 3.Bb5 was legal
                // there too, and the record lost 2.Nf3 Nc6.
                Arguments.of("two plies behind", listOf(e4, e5, nf3, nc6), listOf("e4", "e5"), bb5, BoardDesync.CACHE_BEHIND),
                // A takeback whose cache write was lost: the other side on move.
                Arguments.of("a ply ahead", listOf(e4, e5), listOf("e4", "e5", "Nf3"), nf3, BoardDesync.CACHE_AHEAD),
                // The same side on move, the knight already gone from g1.
                Arguments.of("two plies ahead", listOf(e4, e5), listOf("e4", "e5", "Nf3", "Nc6"), nf3, BoardDesync.CACHE_AHEAD),
            )
    }
}
