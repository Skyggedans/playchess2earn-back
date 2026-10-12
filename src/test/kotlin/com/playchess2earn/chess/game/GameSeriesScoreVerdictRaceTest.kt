package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.aop.framework.ProxyFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionInterceptor
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

/**
 * A fair-play verdict's recount of the series score next to the game's own
 * commands (EG-549).
 *
 * A GUILTY ENGINE_ASSISTANCE verdict takes the round the accused won out of
 * the score, and its overturn puts it back; either recounts the two counters
 * on the games row from the rounds. The rounds themselves were right (EG-445,
 * EG-519), the counters were not, two ways round:
 *
 * - a command that read the game before the verdict committed -- a move of
 *   the next round, a resignation, a rematch offer or its acceptance -- merged
 *   its copy back whole, counters included, and the recount's targeted update
 *   had left the version alone, so nothing refused it: the annulled round
 *   counted again;
 * - a verdict that read the rounds before a round was decided wrote a recount
 *   without that round, after the round's own.
 *
 * The board then showed the wrong score until the next decided round, and on
 * a series that was over, for good. The frame a command published carried the
 * score it had read, whatever the row held by the time it committed.
 *
 * Against Postgres, two transactions committing on their own, pinned as
 * [GameRoundStaleWriteRaceTest] pins them: the first side does its work and
 * holds its transaction until the other is parked behind a lock or done. The
 * annulment runs under its own `@Transactional`, through the proxy Spring would
 * put around it.
 *
 * The series: ann won round 1 as white, bob resigning. In round 2 the seats are
 * swapped -- bob white, ann black -- and two plies in, bob to move; ann leads
 * 1-0, which the board reads as white 0, black 1. A verdict against ann takes
 * her round 1 away.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GameSeriesScoreVerdictRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var rounds: GameRoundRepository

    @Autowired private lateinit var headToHead: HeadToHeadRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    private val cacheManager = mock(CacheManager::class.java)
    private val userService = mock(UserService::class.java)
    private val self = mock(GameService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private lateinit var gameService: GameService
    private lateinit var annulment: RoundAnnulmentService
    private lateinit var ann: User
    private lateinit var bob: User

    @BeforeEach
    fun setUp() {
        ann = users.save(User(email = "eg549-ann@example.com", nickname = "eg549ann", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "eg549-bob@example.com", nickname = "eg549bob", roles = listOf(UserRole.USER)))

        given(cacheManager.getCache(anyString())).willReturn(mock(Cache::class.java))
        @Suppress("UNCHECKED_CAST")
        given(redisTemplate.opsForZSet()).willReturn(mock(ZSetOperations::class.java) as ZSetOperations<String, Any>)
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willAnswer { call ->
            val name = (call.arguments[0] as Authentication).name

            listOf(ann, bob).first { it.nickname == name }
        }

        gameService =
            GameService(
                cacheManager = cacheManager,
                entityManager = entityManager,
                // The real mapper: the frame a command publishes is under test.
                gameMapper = frames(),
                gameMoveMapper = mock(GameMoveMapper::class.java),
                gameRepository = games,
                gamePresenceService = mock(GamePresenceService::class.java),
                gameRoundRepository = rounds,
                lichessMapper = object : LichessMapper() {},
                eventPublisher = mock(ApplicationEventPublisher::class.java),
                lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
                moneyService = mock(MoneyService::class.java),
                maintenanceState = mock(MaintenanceStatePort::class.java),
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

        // The save goes through the real one, as Spring's proxy would.
        given(self.saveGame(nn(any(Game::class.java)))).willAnswer { gameService.saveGame(it.arguments[0] as Game) }
        // A command refused as stale republishes the board; none should be.
        given(self.getGame(GAME)).willReturn(StompGameDto(id = GAME))

        annulment =
            transactional(
                RoundAnnulmentService(
                    gameRepository = games,
                    gameRoundRepository = rounds,
                    headToHeadRepository = headToHead,
                    cacheManager = cacheManager,
                    gameService = mock(GameService::class.java),
                ),
            )
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        listOf("moves", "game_rounds").forEach { jdbc.update("delete from $it where game_id = ?", GAME) }
        jdbc.update("delete from games where id = ?", GAME)
        jdbc.update("delete from lobby where id = ?", GAME)

        users.deleteAll(listOf(ann, bob))
    }

    @Test
    fun `a rematch offer that read the game before a verdict leaves the recount on the row and frames it`() {
        roundOneOver()

        val race = race(first = { annulRoundOne() }, rival = { command(bob, offer()) })

        assertThat(race.first.getOrNull()).isEqualTo(true)
        assertThat(race.rival.exceptionOrNull()).isNull()
        assertThat(roundOne().annulledByCaseId).isEqualTo(CASE)

        assertTheScore(white = 0, black = 0, frame = (race.rival.getOrNull() as GameService.InteractionOutcome).gameDto)
    }

    @Test
    fun `a move of the next round that read the game before a verdict leaves the recount on the row and frames it`() {
        roundTwoUnderWay()

        val race = race(first = { annulRoundOne() }, rival = { moveNf3() })

        assertThat(race.first.getOrNull()).isEqualTo(true)
        assertThat(race.rival.exceptionOrNull()).isNull()
        assertThat(games.findById(GAME).get().sans).isEqualTo("e4 e5 Nf3")

        assertTheScore(white = 0, black = 0, frame = (race.rival.getOrNull() as GameService.MoveOutcome).gameDto)
    }

    @Test
    fun `a rematch accepted over a game read before a verdict opens the next round at the recounted score`() {
        roundOneOver(offeredBy = ann)

        val race = race(first = { annulRoundOne() }, rival = { command(bob, accept()) })

        assertThat(race.first.getOrNull()).isEqualTo(true)
        assertThat(race.rival.exceptionOrNull()).isNull()

        val game = games.findById(GAME).get()

        assertThat(game.currentRoundNumber).isEqualTo(2)
        assertThat(game.whitePlayerNickname).isEqualTo(bob.nickname)

        assertTheScore(white = 0, black = 0, frame = (race.rival.getOrNull() as GameService.InteractionOutcome).gameDto)
    }

    @Test
    fun `a resignation that read the game before a verdict counts its own round and not the annulled one`() {
        roundTwoUnderWay()

        val race = race(first = { annulRoundOne() }, rival = { command(ann, resignation()) })

        assertThat(race.first.getOrNull()).isEqualTo(true)
        assertThat(race.rival.exceptionOrNull()).isNull()
        assertTheResignationStands()

        // Bob, white, has round 2; ann's round 1 counts for nobody.
        assertTheScore(white = 1, black = 0, frame = (race.rival.getOrNull() as GameService.InteractionOutcome).gameDto)
    }

    @Test
    fun `a verdict that recounts while a resignation commits counts the resignation's round`() {
        roundTwoUnderWay()

        val race = race(first = { command(ann, resignation()) }, rival = { annulRoundOne() })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.getOrNull()).isEqualTo(true)
        assertTheResignationStands()

        assertTheScore(white = 1, black = 0)
    }

    @Test
    fun `an overturn that recounts while a resignation commits counts both rounds`() {
        roundTwoUnderWay(roundOneAnnulled = true)

        val race = race(first = { command(ann, resignation()) }, rival = { annulment.restoreAnnulledBy(CASE) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.getOrNull()).isEqualTo(listOf(GameRoundId(GAME, 1)))
        assertTheResignationStands()

        // One each: bob's round 2, and ann's round 1 again.
        assertTheScore(white = 1, black = 1)
    }

    @Test
    fun `a resignation that read the game before an overturn counts the round the overturn put back`() {
        roundTwoUnderWay(roundOneAnnulled = true)

        val race = race(first = { annulment.restoreAnnulledBy(CASE) }, rival = { command(ann, resignation()) })

        assertThat(race.first.getOrNull()).isEqualTo(listOf(GameRoundId(GAME, 1)))
        assertThat(race.rival.exceptionOrNull()).isNull()
        assertTheResignationStands()

        assertTheScore(white = 1, black = 1, frame = (race.rival.getOrNull() as GameService.InteractionOutcome).gameDto)
    }

    /**
     * The series score on the games row once both sides have committed, read
     * past Hibernate, and on the frame of the command that ran beside the
     * verdict when it published one.
     */
    private fun assertTheScore(
        white: Int,
        black: Int,
        frame: StompGameDto? = null,
    ) {
        val row =
            JdbcTemplate(dataSource).queryForMap("select white_player_score, black_player_score from games where id = ?", GAME)

        assertThat(listOf(row["white_player_score"], row["black_player_score"]))
            .`as`("the games row's series score, white then black")
            .isEqualTo(listOf(white, black))

        if (frame != null) {
            assertThat(listOf(frame.whitePlayerScore, frame.blackPlayerScore))
                .`as`("the series score on the command's frame, white then black")
                .isEqualTo(listOf(white, black))
        }
    }

    private fun assertTheResignationStands() {
        val round = rounds.findByGameIdAndNumber(GAME, 2)!!

        assertThat(round.status).isEqualTo(GameStatus.RESIGN)
        assertThat(round.winnerSide).isEqualTo(GameSide.WHITE)
    }

    private fun roundOne(): GameRound = rounds.findByGameIdAndNumber(GAME, 1)!!

    /** The verdict against ann on round 1, which she won. */
    private fun annulRoundOne() = annulment.annulWonBy(CASE, GAME, 1, ann.nickname)

    private fun offer() = StompGameInteractionDto(action = GameAction.OFFER, interaction = GameInteraction.REMATCH)

    private fun accept() = StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.REMATCH)

    private fun resignation() = StompGameInteractionDto(action = GameAction.CONFIRM, interaction = GameInteraction.RESIGN)

    /** [interaction] from [by], through the command's real transaction body. */
    private fun command(
        by: User,
        interaction: StompGameInteractionDto,
    ) = gameService.persistInteraction(authOf(by), GAME, interaction)

    /** Bob's 2.Nf3, ply 3 of round 2, through the move's real transaction body. */
    private fun moveNf3() =
        gameService.persistMove(
            authOf(bob),
            GAME,
            StompGameMoveDto(
                fromSquare = "g1",
                toSquare = "f3",
                uci = "g1f3",
                time = System.currentTimeMillis(),
                number = 3,
                roundNumber = 2,
            ),
        )

    private fun authOf(user: User): Authentication = UsernamePasswordAuthenticationToken(user.nickname, null, emptyList())

    /** Round 1 over, won by ann as white when bob resigned; [offeredBy] offering the next. */
    private fun roundOneOver(offeredBy: User? = null) =
        inTransaction {
            val game =
                Game(
                    id = GAME,
                    lobby = board(white = ann, black = bob),
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.UNLIMITED,
                    status = GameStatus.RESIGN,
                    winnerSide = GameSide.WHITE,
                    conclusionReason = GameConclusionReason.RESIGNATION,
                    concludedBy = bob.nickname,
                    whitePlayerNickname = ann.nickname,
                    blackPlayerNickname = bob.nickname,
                    whitePlayerScore = 1,
                    offerNickname = offeredBy?.nickname,
                    offerId = offeredBy?.let { OFFER_ID },
                    rematchOffered = offeredBy?.let { true },
                )

            entityManager.persist(game)
            entityManager.persist(wonByAnn(game))
        }

    /**
     * Round 2 under way after 1.e4 e5, bob white and to move, ann black; round
     * 1 ann's, or nobody's when [roundOneAnnulled] -- a verdict took it out.
     */
    private fun roundTwoUnderWay(roundOneAnnulled: Boolean = false) =
        inTransaction {
            val game =
                Game(
                    id = GAME,
                    lobby = board(white = bob, black = ann),
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.UNLIMITED,
                    status = GameStatus.PROGRESS,
                    currentSide = GameSide.WHITE,
                    currentRoundNumber = 2,
                    whitePlayerNickname = bob.nickname,
                    blackPlayerNickname = ann.nickname,
                    blackPlayerScore = if (roundOneAnnulled) 0 else 1,
                    fen = AFTER_E5,
                    sans = "e4 e5",
                    halfMoves = 2,
                    fullMoves = 2,
                )

            entityManager.persist(game)
            entityManager.persist(wonByAnn(game).also { if (roundOneAnnulled) it.annulledByCaseId = CASE })
            entityManager.persist(
                GameRound(game = game, number = 2, status = GameStatus.PROGRESS, fen = AFTER_E5, sans = "e4 e5").also {
                    it.halfMoves = 2
                    it.fullMoves = 2
                    it.currentSide = GameSide.WHITE
                    it.whitePlayerId = bob.id
                    it.blackPlayerId = ann.id
                    it.whitePlayerNickname = bob.nickname
                    it.blackPlayerNickname = ann.nickname
                },
            )

            listOf(Triple("e2", "e4", 'P'), Triple("e7", "e5", 'p')).forEachIndexed { index, (from, to, piece) ->
                entityManager.persist(
                    GameMove(
                        gameId = GAME,
                        roundNumber = 2,
                        number = index + 1,
                        game = game,
                        fromSquare = from,
                        toSquare = to,
                        piece = piece,
                        san = to,
                        uci = from + to,
                        side = if (index == 0) GameSide.WHITE else GameSide.BLACK,
                        time = System.currentTimeMillis() - 10_000 + index * 5_000L,
                        whitePlayerTime = 600_000,
                        blackPlayerTime = 600_000,
                    ),
                )
            }
        }

    /** Round 1: ann white, bob black, won by ann when bob resigned. */
    private fun wonByAnn(game: Game) =
        GameRound(game = game, number = 1, status = GameStatus.RESIGN).also {
            it.winnerSide = GameSide.WHITE
            it.conclusionReason = GameConclusionReason.RESIGNATION
            it.concludedBy = bob.nickname
            it.endedAt = Instant.now()
            it.whitePlayerId = ann.id
            it.blackPlayerId = bob.id
            it.whitePlayerNickname = ann.nickname
            it.blackPlayerNickname = bob.nickname
        }

    /** A free board, seated [white] and [black] as the round being played now has them. */
    private fun board(
        white: User,
        black: User,
    ): LobbyGame =
        LobbyGame(
            id = GAME,
            bet = BigDecimal.ZERO,
            timeLimit = GameTimeLimit.UNLIMITED,
            time = 600_000,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.WHITE,
            whitePlayer = white,
            blackPlayer = black,
            creatorNickname = ann.nickname,
            creator = ann,
            type = GameType.PUBLIC,
        ).also { entityManager.persist(it) }

    private class Race(
        val first: Result<Any?>,
        val rival: Result<Any?>,
    )

    /**
     * Runs [first] in a transaction of its own and, once it has done its work
     * -- what it wrote flushed, its rows held -- but not committed, [rival] in
     * another. The first commits once the rival is done or parked on a lock:
     * bounded, so a rival that does neither cannot hang the suite.
     */
    private fun race(
        first: () -> Any?,
        rival: () -> Any?,
    ): Race {
        val firstWorked = CountDownLatch(1)
        val rivalDone = AtomicBoolean(false)

        val firstOutcome =
            executor.submit<Any?> {
                inTransaction {
                    first().also {
                        entityManager.flush()
                        firstWorked.countDown()
                        holdUntil { rivalDone.get() || someoneWaitsOnALock() }
                    }
                }
            }

        assertThat(firstWorked.await(10, TimeUnit.SECONDS)).describedAs("the first side did its work").isTrue()

        val rivalOutcome =
            executor.submit<Any?> {
                try {
                    inTransaction { rival() }
                } finally {
                    rivalDone.set(true)
                }
            }

        return Race(
            first = outcome { firstOutcome.get(20, TimeUnit.SECONDS) },
            rival = outcome { rivalOutcome.get(20, TimeUnit.SECONDS) },
        )
    }

    private fun holdUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        while (System.nanoTime() < deadline) {
            if (condition()) return

            Thread.sleep(10)
        }
    }

    private fun someoneWaitsOnALock(): Boolean =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
            Int::class.java,
        )!! > 0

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
            ReflectionTestUtils.setField(it, "maintenanceDowntime", MaintenanceDowntime(mock(MaintenanceStatePort::class.java)))
        }

    /** [target] under the transaction its `@Transactional` asks for, as Spring's proxy runs it. */
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> transactional(target: T): T =
        ProxyFactory(target)
            .apply {
                isProxyTargetClass = true
                addAdvice(TransactionInterceptor(transactionManager, AnnotationTransactionAttributeSource()))
            }.proxy as T

    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private fun outcome(block: () -> Any?): Result<Any?> =
        try {
            Result.success(block())
        } catch (e: ExecutionException) {
            Result.failure(e.cause!!)
        }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val GAME = "eg549g"
        const val CASE = 11L
        const val OFFER_ID = "eg549-offer"
        const val AFTER_E5 = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2"
    }
}
