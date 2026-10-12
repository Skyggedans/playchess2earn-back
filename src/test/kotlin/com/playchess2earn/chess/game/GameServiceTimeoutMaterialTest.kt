package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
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
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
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
import org.mockito.Mockito.verify
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.time.Duration
import java.util.Optional

/**
 * A flag against a side that cannot mate is a draw (EG-533, owner decisions of
 * 2026-10-12; FIDE 6.9, as on lichess).
 *
 * A fallen flag used to lose to the side whose flag stood whatever that side
 * had left -- a lone king won on time. Now, wherever a flag is settled (the
 * sweep, a move or a command that came after it), the saved game's board is
 * asked whether the side whose flag stands can still mate, by scalachess's rule
 * for the variant. When it cannot, the round is a draw: no winner, both stakes
 * back, the rating scored half a point each, nothing for the series score.
 *
 * The positions are real games (TimeoutMaterialGame), replayed through the
 * wrapper the server judges with.
 */
class GameServiceTimeoutMaterialTest {
    private val cacheManager = mock(CacheManager::class.java)
    private val cache = mock(Cache::class.java)
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val userService = mock(UserService::class.java)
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
            gameRoundRepository = gameRoundRepository,
            lichessMapper = object : LichessMapper() {},
            eventPublisher = eventPublisher,
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = moneyService,
            maintenanceState = mock(MaintenanceStatePort::class.java),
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
            timeoutMetrics = GameTimeoutMetrics(registry, GameTimeoutProperties(frozenClock = Duration.ofSeconds(60))),
            now = { NOW },
        )

    @BeforeEach
    fun stubInfrastructure() {
        given(cacheManager.getCache(anyString())).willReturn(cache)
        given(redisTemplate.opsForZSet()).willReturn(zSet)
        given(redisTemplate.opsForValue()).willReturn(values)
        given(values.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(true)
        given(self.saveGame(nn(any(Game::class.java)))).willReturn(StompGameDto(id = GAME))
        given(gameMapper.mapToStompShortDto(nn(any(StompGameDto::class.java)))).willReturn(StompGameShortDto(id = GAME))
        given(gamePresenceService.offlineDeadlines(GAME)).willReturn(emptyMap())
        given(ratingService.settle(nn(any()), nn(any()), nn(any()), anyDouble(), anyString()))
            .willReturn(RatingService.Settlement(whiteDelta = 0, blackDelta = 0, whiteAfter = 1500, blackAfter = 1500))
        given(moneyService.settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), nn(any())))
            .willReturn(SettlementSummary(stake = BigDecimal("10"), rake = BigDecimal.ZERO, settled = true))
    }

    // ---- the games ---------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(TimeoutMaterialGame::class)
    fun `each game replays to the position it is kept for, and scalachess answers as it says`(fixture: TimeoutMaterialGame) {
        val board = fixture.board()

        assertThat(
            board.fen
                .substringBefore(" ")
                .split("/")
                .take(8)
                .joinToString("/"),
        ).isEqualTo(fixture.placement)
        assertThat(board.isInsufficientMaterial).isEqualTo(fixture.standingSideCannotMate)
    }

    // ---- the sweep -----------------------------------------------------------------

    @Test
    @GameRule("GR-CLOCK-13")
    fun `a flag against a lone king is a draw - no winner, both stakes back, half a point each`() {
        sweep(board(TimeoutMaterialGame.LONE_BLACK_KING))

        val saved = savedGame()

        assertThat(saved.status).isEqualTo(GameStatus.DRAW)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL)
        assertThat(saved.winnerSide).isNull()
        // A rule drew it, nobody chose it: no name the fair-play scan would
        // read as a draw agreed from a won position.
        assertThat(saved.concludedBy).isNull()
        assertThat(saved.currentSide).isNull()
        // The flag did fall.
        assertThat(saved.whitePlayerTime).isZero()
        assertThat(saved.blackPlayerTime).isEqualTo(CLOCK)

        verify(ratingService).settle(nn(any()), nn(any()), nn(any()), eq(0.5), anyString())
        assertThat(paidTo()).isNull()
        // Nobody's win in the series.
        assertThat(SeriesScore.winsByPlayer(listOf(saved.outcome()))).isEmpty()
    }

    @Test
    fun `a flag against a king and rook still loses, as before`() {
        sweep(board(TimeoutMaterialGame.BLACK_ROOK_AGAINST_LONE_KING))

        val saved = savedGame()

        assertThat(saved.status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.TIMEOUT)
        assertThat(saved.winnerSide).isEqualTo(GameSide.BLACK)
        verify(ratingService).settle(nn(any()), nn(any()), nn(any()), eq(0.0), anyString())
        assertThat(paidTo()).isEqualTo(BOB.id)
    }

    @Test
    fun `black's flag against white's lone king is a draw too`() {
        sweep(board(TimeoutMaterialGame.LONE_WHITE_KING))

        val saved = savedGame()

        assertThat(saved.status).isEqualTo(GameStatus.DRAW)
        assertThat(saved.conclusionReason).isEqualTo(GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL)
        assertThat(saved.winnerSide).isNull()
        assertThat(saved.blackPlayerTime).isZero()
        assertThat(saved.whitePlayerTime).isEqualTo(CLOCK)
    }

    @ParameterizedTest
    @EnumSource(TimeoutMaterialGame::class, names = ["BLACK_BISHOP_AGAINST_QUEEN", "BLACK_KNIGHT_AGAINST_QUEEN"])
    fun `a lone minor piece cannot mate a queen's side, so the flag is a draw`(fixture: TimeoutMaterialGame) {
        sweep(board(fixture))

        assertThat(savedGame().status).isEqualTo(GameStatus.DRAW)
        assertThat(savedGame().conclusionReason).isEqualTo(GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL)
    }

    @Test
    fun `a knight can still mate a rook's side, so the flag loses`() {
        // Scalachess's rule, not the lone-king test: K+N mates a king hemmed
        // in by its own rook.
        sweep(board(TimeoutMaterialGame.BLACK_KNIGHT_AGAINST_ROOK))

        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(savedGame().winnerSide).isEqualTo(GameSide.BLACK)
    }

    @Test
    fun `in crazyhouse a lone king on the board can still mate, so the flag loses`() {
        // Black's pawns in hand drop back in: scalachess never calls a
        // crazyhouse side short of material (owner decision 2).
        sweep(board(TimeoutMaterialGame.CRAZYHOUSE_LONE_KING))

        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(savedGame().winnerSide).isEqualTo(GameSide.BLACK)
    }

    @Test
    fun `a Chess960 board is replayed from the round's recorded start`() {
        roundStartsAt(TimeoutMaterialGame.CHESS960_LONE_KING.startFen!!)
        sweep(board(TimeoutMaterialGame.CHESS960_LONE_KING))

        assertThat(savedGame().status).isEqualTo(GameStatus.DRAW)
        assertThat(savedGame().conclusionReason).isEqualTo(GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL)
    }

    @Test
    fun `the board is the saved game's, never the cache's`() {
        // The board cache is twelve plies behind, with black's army still on
        // it; the rows say black has a lone king.
        val game = board(TimeoutMaterialGame.LONE_BLACK_KING)

        given(cache.get(GAME, GameService.LichessCacheEntry::class.java))
            .willReturn(GameService.LichessCacheEntry("standard", game.moves.take(20).map { it.san!! }))
        sweep(game)

        assertThat(savedGame().status).isEqualTo(GameStatus.DRAW)
    }

    @Test
    fun `a board that does not replay is judged as before - the flag loses, and the round still ends`() {
        // The ply rows name a move the board refuses. Nothing can show the
        // side whose flag stands is short of material; refusing would leave
        // the flag unsettled on every tick.
        val plies = TimeoutMaterialGame.LONE_BLACK_KING.plies()

        sweep(board(TimeoutMaterialGame.LONE_BLACK_KING, plies.dropLast(1) + plies.last().copy(san = "Qh8")))

        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(savedGame().winnerSide).isEqualTo(GameSide.BLACK)
    }

    @Test
    fun `a row whose side to move is not the board's is judged by the old rule`() {
        // The wrapper answers for the side not to move on its board. The row
        // says black is on move, the board white: asked, it would answer for
        // black -- the flagged side, a lone king -- and draw a lost flag.
        sweep(board(TimeoutMaterialGame.LONE_BLACK_KING).copy(currentSide = GameSide.BLACK))

        assertThat(savedGame().status).isEqualTo(GameStatus.TIMEOUT)
        assertThat(savedGame().winnerSide).isEqualTo(GameSide.WHITE)
    }

    @Test
    fun `a flag drawn for want of material is still counted as a flag`() {
        sweep(board(TimeoutMaterialGame.LONE_BLACK_KING))

        assertThat(registry.counter(GameTimeoutMetrics.METER, "kind", GameTimeoutMetrics.CLOCK).count()).isEqualTo(1.0)
    }

    // ---- a move or a command after the flag (EG-516) -------------------------------

    @Test
    fun `a move after the flag settles the same draw the sweep would have`() {
        stub(ALICE, board(TimeoutMaterialGame.LONE_BLACK_KING))

        val outcome =
            service.persistMove(
                authentication,
                GAME,
                StompGameMoveDto(fromSquare = "a6", toSquare = "b6", uci = "a6b6", time = 0L, number = 33),
            )

        assertThat(outcome.flagFell).isTrue()
        assertThat(savedGame().status).isEqualTo(GameStatus.DRAW)
        assertThat(savedGame().conclusionReason).isEqualTo(GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL)
        assertThat(savedGame().winnerSide).isNull()
        assertThat(savedGame().concludedBy).isNull()
        assertThat(savedGame().moves).hasSize(32)
    }

    @Test
    fun `a command after the flag settles the same draw the sweep would have`() {
        // Black, the side whose flag stands, resigns after white's fell: on a
        // board where black could still mate that wins on time (EG-516); with
        // black's king alone it is the draw.
        stub(BOB, board(TimeoutMaterialGame.LONE_BLACK_KING))

        val outcome =
            service.persistInteraction(
                authentication,
                GAME,
                StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.RESIGN),
            )

        assertThat(outcome.flagFell).isTrue()
        assertThat(savedGame().status).isEqualTo(GameStatus.DRAW)
        assertThat(savedGame().conclusionReason).isEqualTo(GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL)
        assertThat(savedGame().winnerSide).isNull()
        // Not the resignation's sender: the flag drew it.
        assertThat(savedGame().concludedBy).isNull()
    }

    // ---- fixtures -----------------------------------------------------------------

    private fun sweep(game: Game) {
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game))

        service.checkGameTimers(GAME)
    }

    private fun stub(
        sender: User,
        game: Game,
    ) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(gameRepository.findById(GAME)).willReturn(Optional.of(game))
    }

    private fun roundStartsAt(fen: String) {
        val round = GameRound(gameId = GAME, number = 1, game = mock(Game::class.java), status = GameStatus.PROGRESS)

        round.startFen = fen
        given(gameRoundRepository.findByGameIdAndNumber(GAME, 1)).willReturn(round)
    }

    private fun savedGame(): Game {
        val saved = ArgumentCaptor.forClass(Game::class.java)

        verify(self, atLeastOnce()).saveGame(nn(saved.capture()))

        return saved.value
    }

    /** Whom the settlement paid as the winner: null on a draw. */
    private fun paidTo(): Long? {
        val winner = ArgumentCaptor.forClass(Long::class.java)

        verify(moneyService).settle(anyString(), nn(any(BigDecimal::class.java)), anyLong(), anyLong(), winner.capture())

        return winner.value
    }

    private fun Game.outcome() = RoundOutcome(status, winnerSide, ALICE.id, BOB.id, isAnnulled = false)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /**
     * A staked, rated board alice (white) and bob (black) played [fixture] on,
     * its [plies] as the rows hold them.
     * The side to move flagged: it had [CLOCK] when the last ply was made,
     * 4 s ago, the plies before it 5 s apart.
     */
    private fun board(
        fixture: TimeoutMaterialGame,
        plies: List<TimeoutMaterialGame.Ply> = fixture.plies(),
    ): Game {
        val lastPlyAt = NOW - 4_000
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = BigDecimal("10"),
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 180_000,
                        variant = fixture.variant,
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
                status = GameStatus.PROGRESS,
                currentSide = if (plies.size % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                sans = plies.joinToString(" ") { it.san },
                halfMoves = plies.size,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
                whitePlayerTime = CLOCK,
                blackPlayerTime = CLOCK,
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
                        whitePlayerTime = CLOCK,
                        blackPlayerTime = CLOCK,
                    )
                },
        )
    }

    companion object {
        private const val GAME = "g1"
        private const val NOW = 1_790_000_000_000L

        /** What each side had on its last ply: the side on move ran out a second ago. */
        private const val CLOCK = 3_000

        private val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        private val BOB = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))
    }
}
