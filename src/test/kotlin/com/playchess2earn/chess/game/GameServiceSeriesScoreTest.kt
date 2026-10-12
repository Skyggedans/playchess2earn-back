package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.test.util.ReflectionTestUtils
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The series score is one win per decisive round, however the round was won.
 *
 * The timeout and forfeit paths chained the increment with `.let {}` and
 * counted; resignation and checkmate computed it inside an `.also {}` and threw
 * the copy away — so the result card of a casual game read 0 – 0 after every
 * mate.
 *
 * Against Postgres since EG-549: the score is the games row's, counted from
 * the rounds by the save that decides a round or opens one, under the row's
 * lock — a command's copy no longer carries it. Each case runs the command
 * through GameService's own save and reads the row back, and the frame the
 * save produced; what lies outside the database is mocked.
 */
class GameServiceSeriesScoreTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var rounds: GameRoundRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val cacheManager = mock(CacheManager::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val userService = mock(UserService::class.java)
    private val self = mock(GameService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private lateinit var service: GameService
    private lateinit var alice: User
    private lateinit var bob: User

    @BeforeEach
    fun setUp() {
        alice = users.save(User(email = "series-alice@example.com", nickname = "seriesalice", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "series-bob@example.com", nickname = "seriesbob", roles = listOf(UserRole.USER)))

        // cleanUp() and the lichess replay touch these; an empty cache means the
        // position is rebuilt from the game's own rows.
        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        @Suppress("UNCHECKED_CAST")
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willAnswer { call ->
            val name = (call.arguments[0] as Authentication).name

            listOf(alice, bob).first { it.nickname == name }
        }

        service =
            GameService(
                cacheManager = cacheManager,
                entityManager = entityManager,
                gameMapper = frames(),
                gameMoveMapper = mock(GameMoveMapper::class.java),
                gameRepository = games,
                gamePresenceService = gamePresenceService,
                gameRoundRepository = rounds,
                lichessMapper = object : LichessMapper() {},
                eventPublisher = mock(ApplicationEventPublisher::class.java),
                lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
                moneyService = mock(MoneyService::class.java),
                maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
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
            )

        // The save goes through the real one, as Spring's proxy would.
        given(self.saveGame(nn(any(Game::class.java)))).willAnswer { service.saveGame(it.arguments[0] as Game) }
    }

    @Test
    fun `a resignation credits the opponent with the round`() {
        board()

        val frame = command(alice, resignation())

        assertThat(games.findById(GAME).get().status).isEqualTo(GameStatus.RESIGN)
        assertTheScore(white = 0, black = 1, frame)
    }

    @Test
    @GameRule("GR-SCORE-01")
    fun `a decisive round credits one win to the player who won it, whichever colour they had`() {
        // Round 2, the colours swapped (EG-501): bob white, alice black. Alice
        // won round 1 as white; bob resigns round 2, and alice has two. The
        // row's counters say something else — they are a cache, recounted
        // from the rounds, never added to (EG-445).
        board(round = 2, white = bob, black = alice, whiteScore = 5) {
            played(it, 1, GameStatus.RESIGN, GameSide.WHITE, white = alice, black = bob)
        }

        val frame = command(bob, resignation())

        assertTheScore(white = 0, black = 2, frame)
    }

    @Test
    @GameRule("GR-SCORE-10")
    fun `a draw credits neither side`() {
        // Round 1 drawn, round 2 drawn by agreement: nil–nil.
        board(round = 2, status = GameStatus.OFFER_DRAW, offerer = bob, whiteScore = 1, blackScore = 1) {
            played(it, 1, GameStatus.DRAW, null, white = alice, black = bob)
        }

        val frame = command(alice, StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.DRAW))

        assertThat(games.findById(GAME).get().status).isEqualTo(GameStatus.DRAW)
        assertTheScore(white = 0, black = 0, frame)
    }

    @Test
    fun `a voided round credits nobody`() {
        // An abort before both sides have moved: CANCEL is no conclusion.
        board(round = 2, status = GameStatus.START, whiteScore = 1) {
            played(it, 1, GameStatus.RESIGN, GameSide.WHITE, white = alice, black = bob)
        }

        val frame = command(alice, StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.CANCEL_GAME))

        assertThat(games.findById(GAME).get().status).isEqualTo(GameStatus.CANCEL)
        assertTheScore(white = 1, black = 0, frame)
    }

    @Test
    fun `a forfeit is a win for the opponent`() {
        // Both sides have moved; white's grace window ran out.
        board(plies = FOOLS_MATE.take(2))
        given(gamePresenceService.offlineDeadlines(GAME)).willReturn(mapOf(GameSide.WHITE to 1L))

        @Suppress("UNCHECKED_CAST")
        val values = mock(ValueOperations::class.java) as ValueOperations<String, Any>

        given(redisTemplate.opsForValue()).willReturn(values)
        given(values.setIfAbsent(anyString(), nn(any()), nn(any(Duration::class.java)))).willReturn(true)

        service.checkDisconnectDeadline(GAME)
        entityManager.flush()
        entityManager.clear()

        assertThat(games.findById(GAME).get().status).isEqualTo(GameStatus.FORFEIT)
        assertTheScore(white = 0, black = 1)
    }

    @Test
    fun `a checkmate credits the side that delivered it`() {
        // 1.f3 e5 2.g4 — and black mates with Qh4#.
        board(plies = FOOLS_MATE)

        val frame =
            service
                .persistMove(
                    authOf(bob),
                    GAME,
                    StompGameMoveDto(fromSquare = "d8", toSquare = "h4", uci = "d8h4", time = System.currentTimeMillis(), number = 4),
                ).gameDto
                .also { settle() }

        val game = games.findById(GAME).get()

        assertThat(game.status).isEqualTo(GameStatus.FINISH)
        assertThat(game.conclusionReason).isEqualTo(GameConclusionReason.CHECKMATE)
        assertTheScore(white = 0, black = 1, frame)
    }

    @Test
    fun `each player's wins go with them into the other seat`() {
        // Alice won round 1 as white: 1 – 0 on the board. In round 2 she sits
        // black, and the board reads 0 – 1.
        board(status = GameStatus.RESIGN, winner = GameSide.WHITE, offerer = alice, whiteScore = 1)

        val frame = command(bob, StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.REMATCH))

        val game = games.findById(GAME).get()

        assertThat(game.currentRoundNumber).isEqualTo(2)
        assertThat(game.whitePlayerNickname).isEqualTo(bob.nickname)
        assertTheScore(white = 0, black = 1, frame)
    }

    @Test
    fun `the score the next round opens with is recounted from the rounds`() {
        // Counters a release before EG-445 left off: the rounds are the record.
        board(status = GameStatus.RESIGN, winner = GameSide.WHITE, offerer = alice, whiteScore = 5, blackScore = 3)

        val frame = command(bob, StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.REMATCH))

        assertTheScore(white = 0, black = 1, frame)
    }

    /** The mapper the frames come from, as Spring wires it: nobody online, no wall. */
    private fun frames(): GameMapper =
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
            ReflectionTestUtils.setField(
                it,
                "maintenanceDowntime",
                MaintenanceDowntime(mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java)),
            )
        }

    /** The score on the games row, read again from the database, and on [frame] when there is one. */
    private fun assertTheScore(
        white: Int,
        black: Int,
        frame: StompGameDto? = null,
    ) {
        val row = games.findSeriesScore(GAME)

        assertThat(row).`as`("the games row's series score").isEqualTo(SeriesScoreCounters(white, black))

        if (frame != null) {
            assertThat(SeriesScoreCounters(frame.whitePlayerScore!!, frame.blackPlayerScore!!))
                .`as`("the series score on the save's frame")
                .isEqualTo(SeriesScoreCounters(white, black))
        }
    }

    private fun resignation() = StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.RESIGN)

    /** [interaction] from [by], and the frame its save produced. */
    private fun command(
        by: User,
        interaction: StompGameInteractionDto,
    ): StompGameDto = service.persistInteraction(authOf(by), GAME, interaction).gameDto.also { settle() }

    /** What the command wrote, to the database; nothing of it left in the context. */
    private fun settle() {
        entityManager.flush()
        entityManager.clear()
    }

    private fun authOf(user: User): Authentication = UsernamePasswordAuthenticationToken(user.nickname, null, emptyList())

    /** A ply as the row keeps it: from, to, piece, SAN. */
    private data class Ply(
        val from: String,
        val to: String,
        val piece: Char,
        val san: String,
    )

    /**
     * A free board in round [round], [white] against [black], [status] — a
     * live casual board by default, [plies] already played in it; over, won by
     * [winner], with [offerer] offering the next round — its row carrying
     * [whiteScore] and [blackScore], and an [earlier] round's row. The round
     * on the board has its row too, as its last save left it.
     */
    private fun board(
        round: Int = 1,
        white: User = alice,
        black: User = bob,
        status: GameStatus = GameStatus.PROGRESS,
        winner: GameSide? = null,
        offerer: User? = null,
        plies: List<Ply> = emptyList(),
        whiteScore: Int = 0,
        blackScore: Int = 0,
        earlier: (Game) -> GameRound? = { null },
    ) {
        val lobby =
            LobbyGame(
                id = GAME,
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.UNLIMITED,
                time = 600_000,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = alice.nickname,
                type = GameType.PUBLIC,
                creator = alice,
                whitePlayer = white,
                blackPlayer = black,
            ).also { entityManager.persist(it) }
        val rematch = offerer != null && !status.isInProgress
        val game =
            Game(
                id = GAME,
                lobby = lobby,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.UNLIMITED,
                status = status,
                winnerSide = winner,
                currentSide = if (status.isInProgress) GameSide.WHITE.takeIf { plies.size % 2 == 0 } ?: GameSide.BLACK else null,
                sans = plies.joinToString(" ") { it.san }.ifEmpty { null },
                halfMoves = plies.size,
                currentRoundNumber = round,
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                whitePlayerScore = whiteScore,
                blackPlayerScore = blackScore,
                offerNickname = offerer?.nickname,
                offerId = offerer?.let { "series-offer" },
                rematchOffered = true.takeIf { rematch },
            )

        entityManager.persist(game)
        earlier(game)?.let { entityManager.persist(it) }
        entityManager.persist(
            GameRound(game = game, number = round, status = status, sans = game.sans).also {
                it.winnerSide = winner
                it.halfMoves = plies.size
                it.whitePlayerId = white.id
                it.blackPlayerId = black.id
                it.whitePlayerNickname = white.nickname
                it.blackPlayerNickname = black.nickname

                if (!status.isInProgress) it.endedAt = Instant.now()
            },
        )
        plies.forEachIndexed { index, ply ->
            entityManager.persist(
                GameMove(
                    gameId = GAME,
                    roundNumber = round,
                    number = index + 1,
                    game = game,
                    fromSquare = ply.from,
                    toSquare = ply.to,
                    piece = ply.piece,
                    san = ply.san,
                    uci = ply.from + ply.to,
                    side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                    time = System.currentTimeMillis() - 10_000 + index * 1_000L,
                    whitePlayerTime = 600_000,
                    blackPlayerTime = 600_000,
                ),
            )
        }
        settle()
    }

    /** An earlier round of the series as its row keeps it. */
    private fun played(
        game: Game,
        number: Int,
        status: GameStatus,
        winner: GameSide?,
        white: User,
        black: User,
    ) = GameRound(game = game, number = number, status = status).also {
        it.winnerSide = winner
        it.endedAt = Instant.now()
        it.whitePlayerId = white.id
        it.blackPlayerId = black.id
        it.whitePlayerNickname = white.nickname
        it.blackPlayerNickname = black.nickname
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val GAME = "series1"

        /** 1.f3 e5 2.g4 — black mates next with Qh4#. */
        val FOOLS_MATE =
            listOf(
                Ply("f2", "f3", 'P', "f3"),
                Ply("e7", "e5", 'p', "e5"),
                Ply("g2", "g4", 'P', "g4"),
            )
    }
}
