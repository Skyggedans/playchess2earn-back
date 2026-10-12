package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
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
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.test.util.ReflectionTestUtils
import java.math.BigDecimal
import java.time.temporal.ChronoUnit
import javax.sql.DataSource

/**
 * The rating-history backfill replays what live play rated, as live play
 * rated it (EG-502).
 *
 * Live play rates every decided round of a rated game the moment it ends
 * (`GameService.settleRating`), in the seats that round was played in, with
 * that round's result. The replay used to read the `games` rows instead: a
 * series of three rounds was one game with the last round's result in the
 * seats the lobby has now, a series whose last round was voided was lost, and
 * so was a free tournament game.
 *
 * So the reference here is live play itself: the rounds below are played
 * through GameService's own commands against Postgres, with the real
 * RatingService rating them. What live play wrote to `rating_history`,
 * `user_ratings` and the headline is kept, cleared, the backfill run over the
 * same rounds, and the two compared row for row.
 *
 * One round is the exception, by design: a round a fair-play verdict took out
 * of the score. Live play cannot un-rate a round — the verdict credits the
 * victim's points back (`RatingService.adjust`), a compensating credit. The
 * replay leaves the round out altogether, which is exactly what that credit
 * stands in for. It is the last round its two players played, so the replay
 * is held to what live play said of them before it.
 */
@Import(RatingBackfill::class, RatingService::class)
class RatingBackfillReplayTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var rounds: GameRoundRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var dataSource: DataSource

    @Autowired private lateinit var ratingService: RatingService

    @Autowired private lateinit var backfill: RatingBackfill

    private val cacheManager = mock(CacheManager::class.java)
    private val userService = mock(UserService::class.java)
    private val self = mock(GameService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private lateinit var jdbc: JdbcTemplate
    private lateinit var service: GameService
    private lateinit var annulments: RoundAnnulmentService
    private lateinit var players: List<User>
    private lateinit var ann: User
    private lateinit var bob: User
    private lateinit var cid: User
    private lateinit var dan: User
    private lateinit var eve: User
    private lateinit var fay: User

    @BeforeEach
    fun setUp() {
        jdbc = JdbcTemplate(dataSource)
        ann = player("ann")
        bob = player("bob")
        cid = player("cid")
        dan = player("dan")
        eve = player("eve")
        fay = player("fay")
        players = listOf(ann, bob, cid, dan, eve, fay)

        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        @Suppress("UNCHECKED_CAST")
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willAnswer { call ->
            val name = (call.arguments[0] as Authentication).name

            players.first { it.nickname == name }
        }

        service =
            GameService(
                cacheManager = cacheManager,
                entityManager = entityManager,
                gameMapper = frames(),
                gameMoveMapper = mock(GameMoveMapper::class.java),
                gameRepository = games,
                gamePresenceService = mock(GamePresenceService::class.java),
                gameRoundRepository = rounds,
                lichessMapper = object : LichessMapper() {},
                eventPublisher = mock(ApplicationEventPublisher::class.java),
                lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
                // Enforcement off, as on production: rated rounds settle no money.
                moneyService = MoneyService(balances, ledger, MoneyProperties()),
                maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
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
            )
        annulments = RoundAnnulmentService(games, rounds, cacheManager, service)

        // The save goes through the real one, as Spring's proxy would.
        given(self.saveGame(nn(any(Game::class.java)))).willAnswer { service.saveGame(it.arguments[0] as Game) }
    }

    @Test
    fun `the replay rates every round live play rated, in its own seats, in the order the rounds were played`() {
        // Dan imported a rating at onboarding: live play starts him from it.
        dan = ratingService.seed(dan, DAN_SEED, DAN_SEED.getValue(Speed.BLITZ)).also { settle() }
        val headlinesAtStart = headlines()

        // A staked blitz series of three rounds, the colours swapping each
        // rematch: ann wins as white, a draw with bob white, bob wins as black.
        open(SERIES, white = ann, black = bob)
        resign(SERIES, bob)
        // Two rapid boards of ann's in parallel, their rounds interleaved
        // in time: P1, Q1, Q2, P2. Each was won by white, and white is
        // someone else in each board's second round.
        open(PARALLEL_P, white = ann, black = cid, time = RAPID_MS)
        resign(PARALLEL_P, cid)
        rematch(SERIES, offerer = ann, accepter = bob)
        opening(SERIES, white = bob, black = ann)
        draw(SERIES, offerer = bob, accepter = ann)
        open(PARALLEL_Q, white = dan, black = ann, time = RAPID_MS)
        resign(PARALLEL_Q, ann)
        rematch(PARALLEL_Q, offerer = dan, accepter = ann)
        opening(PARALLEL_Q, white = ann, black = dan)
        resign(PARALLEL_Q, dan)
        rematch(PARALLEL_P, offerer = ann, accepter = cid)
        opening(PARALLEL_P, white = cid, black = ann)
        resign(PARALLEL_P, ann)
        rematch(SERIES, offerer = bob, accepter = ann)
        opening(SERIES, white = ann, black = bob)
        resign(SERIES, ann)
        // A series whose last round was voided before a move: its first
        // round was rated, the void was not.
        open(VOIDED, white = cid, black = dan)
        resign(VOIDED, dan)
        rematch(VOIDED, offerer = cid, accepter = dan)
        abort(VOIDED, cid)
        // A tournament game is rated with nothing staked on it.
        open(TOURNAMENT, white = bob, black = cid, bet = BigDecimal.ZERO, time = RAPID_MS, type = GameType.TOURNAMENT)
        resign(TOURNAMENT, cid)
        // A free game is not rated at all, and a round still on the board is
        // not over: the series it is the last round of keeps its first.
        open(CASUAL, white = ann, black = bob, bet = BigDecimal.ZERO)
        resign(CASUAL, bob)
        open(PENDING, white = cid, black = eve)
        resign(PENDING, eve)
        rematch(PENDING, offerer = cid, accepter = eve)
        // A round a verdict took out of the score and an appeal put back.
        open(RESTORED, white = dan, black = bob, time = RAPID_MS)
        resign(RESTORED, bob)
        assertThat(annulments.annulWonBy(CASE_OVERTURNED, RESTORED, 1, dan.nickname)).isTrue()
        assertThat(annulments.restoreAnnulledBy(CASE_OVERTURNED)).hasSize(1)
        settle()
        // Eve and fay meet twice. The second time, eve's win, a verdict
        // takes out of the score, and it stays out.
        open(KEPT, white = eve, black = fay)
        resign(KEPT, eve)
        val beforeAnnulled = ratingsOf(eve, fay)
        val headlinesBeforeAnnulled = headlines().filterKeys { it in setOf(eve.id, fay.id) }
        open(ANNULLED, white = eve, black = fay)
        resign(ANNULLED, fay)
        assertThat(annulments.annulWonBy(CASE_STANDING, ANNULLED, 1, eve.nickname)).isTrue()
        settle()

        val liveHistory = history()
        val liveRatings = ratings()
        val liveHeadlines = headlines()

        assertThat(liveHistory.map { it.gameId }.distinct())
            .`as`("live play rated every decided round of a rated game")
            .containsExactlyInAnyOrder(SERIES, PARALLEL_P, PARALLEL_Q, VOIDED, TOURNAMENT, PENDING, RESTORED, KEPT, ANNULLED)

        // What a database that never rated a game holds: no history, no
        // ratings but dan's imported one, every headline where it started.
        jdbc.update("delete from rating_history")
        jdbc.update("delete from user_ratings")
        headlinesAtStart.forEach { (id, rating) -> jdbc.update("update users set rating = ? where id = ?", rating, id) }
        settle()
        dan = ratingService.seed(users.findById(dan.id!!).get(), DAN_SEED, DAN_SEED.getValue(Speed.BLITZ)).also { settle() }

        backfill.apply(backfill.plan())
        settle()

        assertThat(history())
            .`as`("rating_history, row for row, per player in play order")
            .containsExactlyElementsOf(liveHistory.filterNot { it.gameId == ANNULLED })
        assertThat(ratings())
            .`as`("user_ratings")
            .containsExactlyElementsOf(
                (liveRatings.filterNot { it.userId == eve.id || it.userId == fay.id } + beforeAnnulled).sortedWith(RATING_ORDER),
            )
        assertThat(headlines())
            .`as`("the headline ratings")
            .isEqualTo(liveHeadlines + headlinesBeforeAnnulled)
    }

    @Test
    fun `each replayed point is dated when its round ended, not when the backfill ran`() {
        // Live play dates a point at its settlement, the moment the round
        // ended. A replay that dated them all at the backfill would draw a
        // player's whole curve at one instant.
        open(SERIES, white = ann, black = bob)
        resign(SERIES, bob)
        rematch(SERIES, offerer = ann, accepter = bob)
        opening(SERIES, white = bob, black = ann)
        resign(SERIES, ann)
        jdbc.update("update game_rounds set ended_at = now() - interval '3 days' where game_id = ? and number = 1", SERIES)
        jdbc.update("update game_rounds set ended_at = now() - interval '2 days' where game_id = ? and number = 2", SERIES)
        jdbc.update("delete from rating_history")
        jdbc.update("delete from user_ratings")
        settle()

        backfill.apply(backfill.plan())
        settle()

        val ended =
            jdbc.query("select ended_at from game_rounds where game_id = ? order by number", { rs, _ ->
                rs.getTimestamp("ended_at").toInstant().truncatedTo(ChronoUnit.MILLIS)
            }, SERIES)

        listOf(ann, bob).forEach { player ->
            assertThat(
                jdbc.query("select created_at from rating_history where user_id = ? order by created_at, id", { rs, _ ->
                    rs.getTimestamp("created_at").toInstant()
                }, player.id),
            ).`as`("${player.nickname}'s points").containsExactlyElementsOf(ended)
            assertThat(
                jdbc.queryForObject("select last_played_at from user_ratings where user_id = ?", { rs, _ ->
                    rs.getTimestamp("last_played_at").toInstant()
                }, player.id),
            ).`as`("${player.nickname}'s last game").isEqualTo(ended.last())
        }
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

    private fun player(name: String): User =
        users.save(User(email = "replay-$name@example.com", nickname = "replay$name", roles = listOf(UserRole.USER)))

    /** A rated board in its first round, [white] against [black], live and waiting for a decision. */
    private fun open(
        id: String,
        white: User,
        black: User,
        bet: BigDecimal = STAKE,
        time: Int = BLITZ_MS,
        type: GameType = GameType.PUBLIC,
    ) {
        val lobby =
            LobbyGame(
                id = id,
                bet = bet,
                timeLimit = GameTimeLimit.LIMITED,
                time = time,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = white.nickname,
                type = type,
                creator = white,
                whitePlayer = white,
                blackPlayer = black,
            ).also { entityManager.persist(it) }
        val game =
            Game(
                id = id,
                lobby = lobby,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
                currentSide = GameSide.WHITE,
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                whitePlayerTime = time,
                blackPlayerTime = time,
            ).also { entityManager.persist(it) }

        entityManager.persist(
            GameRound(game = game, number = 1, status = GameStatus.PROGRESS).also {
                it.whitePlayerId = white.id
                it.blackPlayerId = black.id
                it.whitePlayerNickname = white.nickname
                it.blackPlayerNickname = black.nickname
                it.whitePlayerTime = time
                it.blackPlayerTime = time
            },
        )
        settle()
    }

    private fun resign(
        id: String,
        by: User,
    ) = command(id, by, GameAction.CONFIRM, GameInteraction.RESIGN)

    private fun draw(
        id: String,
        offerer: User,
        accepter: User,
    ) {
        command(id, offerer, GameAction.OFFER, GameInteraction.DRAW)
        command(id, accepter, GameAction.CONFIRM, GameInteraction.DRAW)
    }

    private fun rematch(
        id: String,
        offerer: User,
        accepter: User,
    ) {
        command(id, offerer, GameAction.OFFER, GameInteraction.REMATCH)
        command(id, accepter, GameAction.CONFIRM, GameInteraction.REMATCH)
    }

    /** Aborts a round no move has been played in: a void. */
    private fun abort(
        id: String,
        by: User,
    ) = command(id, by, GameAction.CONFIRM, GameInteraction.CANCEL_GAME)

    /** 1.e4 e5 — both sides have moved, so what follows decides the round. */
    private fun opening(
        id: String,
        white: User,
        black: User,
    ) {
        move(id, white, "e2", "e4", 1)
        move(id, black, "e7", "e5", 2)
    }

    private fun move(
        id: String,
        by: User,
        from: String,
        to: String,
        number: Int,
    ) {
        service.persistMove(
            authOf(by),
            id,
            StompGameMoveDto(fromSquare = from, toSquare = to, uci = from + to, time = System.currentTimeMillis(), number = number),
        )
        settle()
    }

    private fun command(
        id: String,
        by: User,
        action: GameAction,
        interaction: GameInteraction,
    ) {
        service.persistInteraction(authOf(by), id, StompGameInteractionDto(action = action, interaction = interaction))
        settle()
    }

    /** What was written, to the database; nothing of it left in the context. */
    private fun settle() {
        entityManager.flush()
        entityManager.clear()
    }

    private fun authOf(user: User): Authentication = UsernamePasswordAuthenticationToken(user.nickname, null, emptyList())

    /** One point of a player's rating history, as it reads: who, which category, where it left them, which game. */
    private data class HistoryRow(
        val userId: Long,
        val variant: String,
        val speed: String,
        val rating: Double,
        val rd: Double,
        val volatility: Double,
        val gameId: String,
    )

    private data class RatingRow(
        val userId: Long,
        val variant: String,
        val speed: String,
        val rating: Double,
        val rd: Double,
        val volatility: Double,
        val gamesCount: Int,
        val peak: Double,
        val lowest: Double,
    )

    /** Every player's history, each in the order it was written. */
    private fun history(): List<HistoryRow> =
        jdbc.query(
            """
            select user_id, variant, speed, rating, rd, volatility, game_id
              from rating_history
             order by user_id, created_at, id
            """,
        ) { rs, _ ->
            HistoryRow(
                rs.getLong("user_id"),
                rs.getString("variant"),
                rs.getString("speed"),
                rs.getDouble("rating"),
                rs.getDouble("rd"),
                rs.getDouble("volatility"),
                rs.getString("game_id"),
            )
        }

    private fun ratings(vararg of: User): List<RatingRow> {
        val ids = (of.toList().ifEmpty { players }).map { it.id!! }.toSet()

        return jdbc
            .query("select user_id, variant, speed, rating, rd, volatility, games_count, peak, lowest from user_ratings") { rs, _ ->
                RatingRow(
                    rs.getLong("user_id"),
                    rs.getString("variant"),
                    rs.getString("speed"),
                    rs.getDouble("rating"),
                    rs.getDouble("rd"),
                    rs.getDouble("volatility"),
                    rs.getInt("games_count"),
                    rs.getDouble("peak"),
                    rs.getDouble("lowest"),
                )
            }.filter { it.userId in ids }
            .sortedWith(RATING_ORDER)
    }

    private fun ratingsOf(vararg of: User) = ratings(*of)

    private fun headlines(): Map<Long?, Int> = players.associate { it.id to users.findById(it.id!!).get().rating }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val SERIES = "rbSeries"
        const val PARALLEL_P = "rbParalP"
        const val PARALLEL_Q = "rbParalQ"
        const val VOIDED = "rbVoided"
        const val TOURNAMENT = "rbTourny"
        const val CASUAL = "rbCasual"
        const val PENDING = "rbPendng"
        const val RESTORED = "rbRestor"
        const val KEPT = "rbKeptRd"
        const val ANNULLED = "rbAnnuld"

        const val CASE_OVERTURNED = 900L
        const val CASE_STANDING = 901L

        const val BLITZ_MS = 300_000
        const val RAPID_MS = 600_000

        val STAKE = BigDecimal("5.00")

        val DAN_SEED = mapOf(Speed.BULLET to 1850, Speed.BLITZ to 1825, Speed.RAPID to 1800, Speed.CLASSICAL to 1775)

        private val RATING_ORDER = compareBy<RatingRow>({ it.userId }, { it.variant }, { it.speed })
    }
}
