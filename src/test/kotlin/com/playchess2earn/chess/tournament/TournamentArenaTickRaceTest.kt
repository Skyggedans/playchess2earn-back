package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.lobby.GameIdGenerator
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.springframework.aop.framework.ProxyFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionInterceptor
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

/**
 * Two pairing ticks of one arena at the same moment (EG-515).
 *
 * The tick runs every second on every replica, and the only thing between two
 * of them was a Redis claim that lapses after 2 s. A tick that outlived it —
 * a big opening field, a slow database, a scheduler thread held up elsewhere —
 * overlapped the next replica's: both read the same free players from
 * committed rows, both seated them, and each player got two boards, one of
 * which ran into the first-move deadline and scored a forfeit against them.
 *
 * Against Postgres because the thing under test is a database lock; a mocked
 * repository has none. Each tick and each finish runs through a real
 * transactional proxy, so it commits in a transaction of its own as it does
 * when the scheduler calls it, and the rows are removed after each test.
 *
 * The interleaving is pinned rather than left to the scheduler: the first
 * actor is held inside its transaction until the rival has either finished
 * (stepped aside, or done the damage) or is parked behind a lock.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class TournamentArenaTickRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var tournaments: TournamentRepository

    @Autowired private lateinit var players: TournamentPlayerRepository

    @Autowired private lateinit var pairings: TournamentPairingRepository

    @Autowired private lateinit var reminders: TournamentReminderRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val lobby = mock(LobbyService::class.java)
    private val broadcaster = mock(TournamentBroadcaster::class.java)
    private val queryService = mock(TournamentQueryService::class.java)

    private val executor = Executors.newFixedThreadPool(3)

    /** Set by a test whose first actor is a tick: its first board waits for the rival. */
    private var holdTheFirstBoard = false

    /** Set by a test whose first actor is a finish: it waits for the rival once it has moved the status. */
    private var holdTheFinish = false

    private val firstActorHeld = CountDownLatch(1)

    @Volatile private var rival: Future<*>? = null

    @Volatile private var rivalDoneWhileHeld = false

    private val boardsOpened = AtomicInteger()

    /** A game id the lobby hands out a second time, to make the database refuse that board. */
    @Volatile private var reuseTheFirstGameIdOnBoard: Int? = null

    @Volatile private var refusedPair: Pair<Long, Long>? = null

    private lateinit var arena: TournamentArenaService
    private lateinit var lifecycle: TournamentLifecycleService
    private lateinit var organizer: User
    private lateinit var tournament: Tournament
    private val people = mutableListOf<User>()
    private val claimKeys = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        organizer = users.save(user("eg515org"))

        arena =
            transactional(
                TournamentArenaService(
                    tournamentRepository = tournaments,
                    playerRepository = players,
                    pairingRepository = pairings,
                    lobbyService = lobby,
                    broadcaster = broadcaster,
                    properties = TournamentProperties(),
                    eventPublisher = ApplicationEventPublisher { },
                    viewerCountService = mock(GameViewerCountService::class.java),
                    transactionManager = transactionManager,
                ),
            )

        lifecycle =
            transactional(
                TournamentLifecycleService(
                    tournamentRepository = tournaments,
                    playerRepository = players,
                    reminderRepository = reminders,
                    pairingRepository = pairings,
                    resultService = mock(TournamentResultService::class.java),
                    settlementService = mock(TournamentSettlementService::class.java),
                    guard = mock(TournamentGuard::class.java),
                    properties = TournamentProperties(),
                    eventPublisher = ApplicationEventPublisher { },
                    queryService = queryService,
                ),
            )

        var firstGameId: String? = null

        doAnswer { call ->
            val white = call.getArgument<User>(2)
            val black = call.getArgument<User>(3)
            val board = boardsOpened.incrementAndGet()

            if (holdTheFirstBoard && board == 1) {
                firstActorHeld.countDown()
                holdUntilTheRivalHasTried()
            }

            val reused = if (board == reuseTheFirstGameIdOnBoard) firstGameId else null

            if (reused != null) refusedPair = white.id!! to black.id!!

            lobbyGame(white, black, id = reused).also { if (board == 1) firstGameId = it.id }
        }.`when`(lobby).createTournamentPairing(
            anyText(),
            anyUser(),
            anyUser(),
            anyUser(),
            nn(any(GameVariant::class.java)),
            nn(any(GameTimeLimit::class.java)),
            anyInt(),
            anyInt(),
            anyBoolean(),
        )

        doAnswer {
            if (holdTheFinish) {
                firstActorHeld.countDown()
                holdUntilTheRivalHasTried()
            }

            null
        }.`when`(queryService).publishSnapshot(anyText())
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        if (!::tournament.isInitialized) {
            users.deleteAll(people + organizer)

            return
        }

        val jdbc = JdbcTemplate(dataSource)

        jdbc.update("delete from tournament_pairings where tournament_id = ?", tournament.id)
        jdbc.update("delete from tournament_players where tournament_id = ?", tournament.id)
        jdbc.update("delete from tournaments where id = ?", tournament.id)
        users.deleteAll(people + organizer)

        RedisTest.redisTemplate.delete(claimKeys)
        RedisTest.redisTemplate.opsForZSet().remove("tournament:tick:due", tournament.id)
    }

    @Test
    @GameRule("GR-PRES-14")
    fun `two ticks of one arena at once seat nobody twice, and the second steps aside without waiting`() {
        running(entrants = 4)
        holdTheFirstBoard = true

        val first = executor.submit { arena.tick(tournament.id) }

        awaitTheFirstActor()
        rival = executor.submit { arena.tick(tournament.id) }

        first.get(15, TimeUnit.SECONDS)
        rival!!.get(15, TimeUnit.SECONDS)

        assertThat(rivalDoneWhileHeld)
            .describedAs("the second tick returned while the first was still pairing, instead of waiting for it")
            .isTrue()
        assertNobodySeatedTwice()
        assertThat(openBoards()).hasSize(2)
    }

    @Test
    fun `a tick that outlives its two-second Redis claim still does not overlap the next replica's`() {
        running(entrants = 4)
        holdTheFirstBoard = true

        val guard = TournamentGuard(RedisTest.redisTemplate)
        val claimKey = "tournament:tick:lock:${tournament.id}"

        claimKeys += claimKey
        guard.scheduleTick(tournament.id, Instant.now().minusSeconds(1))

        val replicaOne = schedule(guard)
        val replicaTwo = schedule(guard)

        val first = executor.submit { replicaOne.tickArena() }

        awaitTheFirstActor()

        // The first tick is still inside its transaction; wait the claim out.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        while (RedisTest.redisTemplate.hasKey(claimKey) && System.nanoTime() < deadline) {
            Thread.sleep(50)
        }

        assertThat(RedisTest.redisTemplate.hasKey(claimKey)).describedAs("the first replica's claim lapsed").isFalse()

        rival = executor.submit { replicaTwo.tickArena() }

        rival!!.get(15, TimeUnit.SECONDS)

        // The Redis guard no longer stood between them: the second replica
        // claimed the tick for itself.
        assertThat(RedisTest.redisTemplate.hasKey(claimKey)).describedAs("the second replica claimed the tick").isTrue()

        first.get(15, TimeUnit.SECONDS)

        assertNobodySeatedTwice()
        assertThat(openBoards()).hasSize(2)
    }

    @Test
    fun `a tick that runs while the arena is being finished opens no board`() {
        running(entrants = 4, endsAt = Instant.now().minusSeconds(1))
        holdTheFinish = true

        val finish = executor.submit { lifecycle.finish(tournament.id) }

        awaitTheFirstActor()
        rival = executor.submit { arena.tick(tournament.id) }

        finish.get(15, TimeUnit.SECONDS)
        rival!!.get(15, TimeUnit.SECONDS)

        assertThat(tournaments.findById(tournament.id).get().status).isEqualTo(TournamentStatus.FINISHING)
        assertThat(openBoards()).describedAs("boards opened in a tournament that had stopped pairing").isEmpty()
    }

    @Test
    fun `a finish that meets a tick in progress steps aside without waiting, and the next beat finishes it`() {
        running(entrants = 4, endsAt = Instant.now().minusSeconds(1))
        holdTheFirstBoard = true

        val tick = executor.submit { arena.tick(tournament.id) }

        awaitTheFirstActor()
        rival = executor.submit { lifecycle.finish(tournament.id) }

        tick.get(15, TimeUnit.SECONDS)
        rival!!.get(15, TimeUnit.SECONDS)

        assertThat(rivalDoneWhileHeld)
            .describedAs("the finish returned while the tick was still pairing, instead of waiting for it")
            .isTrue()
        assertThat(tournaments.findById(tournament.id).get().status).isEqualTo(TournamentStatus.RUNNING)
        assertThat(openBoards()).hasSize(2)

        lifecycle.finish(tournament.id)

        assertThat(tournaments.findById(tournament.id).get().status).isEqualTo(TournamentStatus.FINISHING)
    }

    @Test
    fun `a board the database refuses does not take the tick's other boards with it`() {
        running(entrants = 6)
        reuseTheFirstGameIdOnBoard = 2

        assertThatCode { arena.tick(tournament.id) }.doesNotThrowAnyException()

        val (refusedWhite, refusedBlack) = refusedPair!!
        val seated = openBoards().flatMap { listOf(it.whiteUserId, it.blackUserId) }

        assertThat(openBoards()).hasSize(2)
        assertThat(seated).doesNotContain(refusedWhite, refusedBlack)
    }

    /**
     * A schema change asks for the whole table, and Postgres queues every
     * later reader and writer behind it. A tick whose own transaction kept
     * the tables it had read while a board's transaction waited in that queue
     * would be a deadlock Postgres cannot see — the tick waits for its board
     * in the application, not in the database — and a migration on deploy, or
     * Hibernate's own schema update, would hang the arena and the node's
     * scheduler thread with it.
     */
    @ParameterizedTest
    @ValueSource(strings = ["tournaments", "tournament_players", "tournament_pairings"])
    fun `a schema change on the arena's tables is not stuck behind a tick opening its boards`(table: String) {
        running(entrants = 4)
        holdTheFirstBoard = true

        val tick = executor.submit { arena.tick(tournament.id) }

        awaitTheFirstActor()

        val schemaChange =
            executor.submit {
                dataSource.connection.use { connection ->
                    connection.autoCommit = false
                    connection.createStatement().use {
                        it.execute("set local lock_timeout = '3s'")
                        it.execute("lock table $table in access exclusive mode")
                    }
                    connection.rollback()
                }
            }

        rival = schemaChange

        assertThatCode { schemaChange.get(15, TimeUnit.SECONDS) }
            .describedAs("the schema change got $table")
            .doesNotThrowAnyException()

        tick.get(15, TimeUnit.SECONDS)

        assertThat(openBoards()).hasSize(2)
    }

    /** A RUNNING arena with [entrants] registered players, nobody on a board. */
    private fun running(
        entrants: Int,
        endsAt: Instant = Instant.now().plus(Duration.ofMinutes(50)),
    ) {
        tournament =
            tournaments.saveAndFlush(
                Tournament(
                    name = "eg515",
                    slug = "eg515-${System.nanoTime()}",
                    status = TournamentStatus.RUNNING,
                    organizer = organizer,
                    startsAt = endsAt.minus(Duration.ofMinutes(60)),
                    endsAt = endsAt,
                    durationMins = 60,
                    startedAt = endsAt.minus(Duration.ofMinutes(60)),
                ),
            )

        repeat(entrants) { index ->
            val who = users.save(user("eg515p$index")).also { people += it }

            players.saveAndFlush(TournamentPlayer(tournament = tournament, user = who))
        }
    }

    /** Replica-local copy of the arena's clocks, sharing the database and Redis with the other. */
    private fun schedule(guard: TournamentGuard) =
        TournamentSchedule(
            arenaService = arena,
            lifecycleService = lifecycle,
            resultService = mock(TournamentResultService::class.java),
            tournamentRepository = tournaments,
            pairingRepository = pairings,
            gameRepository = mock(GameRepository::class.java),
            guard = guard,
        )

    private fun openBoards(): List<TournamentPairing> = pairings.findAllByTournamentIdAndFinishedAtIsNull(tournament.id)

    private fun assertNobodySeatedTwice() {
        val seats =
            openBoards()
                .flatMap { listOf(it.whiteUserId, it.blackUserId) }
                .groupingBy { it }
                .eachCount()

        assertThat(seats.filterValues { it > 1 }).describedAs("players seated on more than one open board").isEmpty()
    }

    private fun awaitTheFirstActor() {
        assertThat(firstActorHeld.await(10, TimeUnit.SECONDS)).describedAs("the first actor is inside its transaction").isTrue()
    }

    /**
     * Keeps the first actor's transaction open until the rival has tried: it
     * has returned, or Postgres has it waiting on a lock. Bounded, so a rival
     * that does neither cannot hang the suite.
     */
    private fun holdUntilTheRivalHasTried() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

        while (System.nanoTime() < deadline) {
            val started = rival

            if (started != null && started.isDone) {
                rivalDoneWhileHeld = true

                return
            }

            if (started != null && someoneWaitsOnALock()) return

            Thread.sleep(10)
        }
    }

    private fun someoneWaitsOnALock(): Boolean =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
            Int::class.java,
        )!! > 0

    /** The service behind the same transaction advice the application context gives it. */
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> transactional(target: T): T =
        ProxyFactory(target)
            .apply {
                isProxyTargetClass = true
                addAdvice(TransactionInterceptor(transactionManager, AnnotationTransactionAttributeSource()))
            }.proxy as T

    private fun lobbyGame(
        white: User,
        black: User,
        id: String?,
    ) = LobbyGame(
        id = id ?: GameIdGenerator.generateId(),
        bet = BigDecimal.ZERO,
        timeLimit = GameTimeLimit.LIMITED,
        time = 180_000,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.WHITE,
        whitePlayer = white,
        blackPlayer = black,
        status = LobbyGameStatus.ACCEPTED,
        creatorNickname = white.nickname,
        acceptedNickname = black.nickname,
        creator = organizer,
        type = GameType.TOURNAMENT,
        tournamentId = tournament.id,
    )

    private fun user(nickname: String) =
        User(
            email = "$nickname-${System.nanoTime()}@example.com",
            nickname = "$nickname${System.nanoTime() % 100_000}",
            roles = listOf(UserRole.USER),
        )

    private fun anyUser(): User = nn(any(User::class.java))

    private fun anyText(): String = nn(anyString())

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
