package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.event.AnalyzeGameEvent
import com.playchess2earn.chess.shared.event.GameAnalysisReadyEvent
import com.playchess2earn.chess.shared.replica.Replica
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.core.task.TaskRejectedException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A round's engine pass is claimed before it runs, and only the claim's holder
 * may finish it (EG-529).
 *
 * Every replica used to re-queue every PENDING row of the cluster from its
 * ready listener: no claim, no bound. A booting replica re-ran the rounds the
 * live one was analysing, a failing duplicate turned a READY round FAILED, and
 * past the analysis pool's 104 slots `execute` threw out of the listener and the
 * app never started.
 *
 * Against Postgres because the claim is a conditional UPDATE and its point is
 * what two transactions see; a mocked repository has no rows to race for. The
 * class runs outside the ambient `@DataJpaTest` transaction so each step commits
 * on its own, as each replica's does, and removes its rows afterwards.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GameAnalysisClaimTest : PostgresRepositoryTest() {
    @Autowired private lateinit var analyses: GameAnalysisRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var jdbc: JdbcTemplate

    private val pools = mutableListOf<ThreadPoolTaskExecutor>()

    private val release = CountDownLatch(1)

    private val now: Instant = Instant.parse("2026-10-08T12:00:00Z")

    @AfterEach
    fun tearDown() {
        release.countDown()
        pools.forEach { it.shutdown() }
        jdbc.update("delete from game_analyses where game_id like 'eg529-%'")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun tx(): TransactionTemplate = TransactionTemplate(transactionManager)

    /** The production pool's shape (`analysis.executor.*`): 2 core, 4 max, 100 queued. */
    private fun pool(): ThreadPoolTaskExecutor =
        ThreadPoolTaskExecutor()
            .apply {
                corePoolSize = 2
                maxPoolSize = 4
                queueCapacity = 100
                setWaitForTasksToCompleteOnShutdown(true)
                setAwaitTerminationSeconds(30)
                initialize()
            }.also { pools += it }

    /** Occupies [slots] of [pool] until the test ends. */
    private fun occupy(
        pool: ThreadPoolTaskExecutor,
        slots: Int,
    ) {
        repeat(slots) { pool.execute { release.await() } }
    }

    private fun replica(id: String): Replica = mock(Replica::class.java).also { given(it.id).willReturn(id) }

    private fun service(
        replicaId: String = "replica-a",
        pool: ThreadPoolTaskExecutor = pool(),
        self: GameAnalysisService = mock(GameAnalysisService::class.java),
        client: AnalysisEngineClient = mock(AnalysisEngineClient::class.java),
        antiCheat: AntiCheatProperties = AntiCheatProperties(),
        properties: AnalysisProperties = AnalysisProperties(),
        events: ApplicationEventPublisher = ApplicationEventPublisher { },
    ): GameAnalysisService =
        GameAnalysisService(
            client = client,
            fenReplay = FenReplay(object : LichessMapper() {}),
            gameAnalysisRepository = analyses,
            gameRepository = mock(GameRepository::class.java),
            objectMapper = ObjectMapper(),
            positionEvaluationRepository = mock(PositionEvaluationRepository::class.java),
            properties = properties,
            autoProperties = AnalysisAutoProperties(),
            antiCheat = antiCheat,
            eventPublisher = events,
            analysisExecutor = pool,
            replica = replica(replicaId),
            clock = Clock.fixed(now, ZoneOffset.UTC),
            self = self,
        )

    private fun row(
        index: Int,
        status: GameAnalysisStatus = GameAnalysisStatus.PENDING,
        source: GameAnalysisSource? = GameAnalysisSource.ON_DEMAND,
        claimedAt: Instant? = null,
        claimedBy: String? = null,
    ): GameAnalysis =
        analyses.save(
            GameAnalysis(
                gameId = "eg529-$index",
                roundNumber = 1,
                status = status,
                source = source,
                claimedAt = claimedAt,
                claimedBy = claimedBy,
            ),
        )

    private fun reload(index: Int): GameAnalysis = analyses.findById(GameAnalysisId("eg529-$index", 1)).orElseThrow()

    /** A `self` whose runAnalysis records the round it was handed and returns. */
    private fun recording(handed: MutableCollection<String>): GameAnalysisService =
        mock(GameAnalysisService::class.java).also { self ->
            doAnswer { handed += it.getArgument<AnalyzeGameEvent>(0).gameId }
                .`when`(self)
                .runAnalysis(nn(any(AnalyzeGameEvent::class.java)))
        }

    /** A `self` whose runAnalysis holds its pool thread until the test ends. */
    private fun blocking(): GameAnalysisService =
        mock(GameAnalysisService::class.java).also { self ->
            doAnswer { release.await() }
                .`when`(self)
                .runAnalysis(nn(any(AnalyzeGameEvent::class.java)))
        }

    /** Tasks the pool has taken on: every one of them blocks, so none has finished. */
    private fun queued(pool: ThreadPoolTaskExecutor): Int = pool.poolSize + pool.queueSize

    // --- a bounded pass ----------------------------------------------------

    @Test
    fun `150 pending rounds and a full pool - the pass throws nothing and every round stays pending`() {
        // The boot crash: 104 slots, and the 105th execute threw out of the
        // ready listener. Today the pool is already full of work.
        repeat(150) { row(it) }
        val pool = pool()
        occupy(pool, 104)
        val service = service(pool = pool, self = blocking())

        assertThatCode { service.recoverPendingAnalyses() }.doesNotThrowAnyException()

        assertThat(queued(pool)).isEqualTo(104)
        assertThat((0 until 150).map { reload(it).status }).containsOnly(GameAnalysisStatus.PENDING)
    }

    @Test
    fun `a pass hands the pool no more than it has room for`() {
        repeat(150) { row(it) }
        val pool = pool()
        occupy(pool, 96)
        val roomy = AnalysisProperties(recovery = AnalysisProperties.Recovery(batch = 1_000))
        val service = service(pool = pool, self = blocking(), properties = roomy)

        assertThatCode { service.recoverPendingAnalyses() }.doesNotThrowAnyException()

        // 96 of 104 slots taken: eight more fit, and the other 142 wait.
        assertThat(queued(pool)).isEqualTo(104)
        assertThat((0 until 150).map { reload(it).status }).containsOnly(GameAnalysisStatus.PENDING)
    }

    @Test
    fun `a pass hands out a batch at most, leaving room for the rounds players are waiting on`() {
        repeat(150) { row(it) }
        val pool = pool()
        val service = service(pool = pool, self = blocking())

        assertThatCode { service.recoverPendingAnalyses() }.doesNotThrowAnyException()

        assertThat(queued(pool)).isEqualTo(AnalysisProperties.Recovery().batch)
    }

    @Test
    fun `a pool that fills up under the pass leaves the rest pending instead of throwing`() {
        // The room is read before the pass, and a player's request can take a
        // slot in between: this pool takes three and then refuses.
        repeat(10) { row(it) }
        val taken = AtomicInteger()
        val pool =
            object : ThreadPoolTaskExecutor() {
                override fun execute(task: Runnable) {
                    if (taken.incrementAndGet() > 3) throw TaskRejectedException("filled up meanwhile")

                    super.execute(task)
                }
            }.apply {
                // Bounded like production's, so the room it reports is real.
                corePoolSize = 2
                maxPoolSize = 4
                queueCapacity = 100
                setWaitForTasksToCompleteOnShutdown(true)
                initialize()
            }.also { pools += it }
        val service = service(pool = pool, self = blocking())

        assertThatCode { service.recoverPendingAnalyses() }.doesNotThrowAnyException()

        assertThat(queued(pool)).isEqualTo(3)
        assertThat((0 until 10).map { reload(it).status }).containsOnly(GameAnalysisStatus.PENDING)
    }

    @Test
    fun `an unbounded pool takes a full batch`() {
        // ThreadPoolTaskExecutor's defaults: max threads and queue capacity are
        // both Int.MAX_VALUE, and their sum must not wrap round to "no room".
        repeat(30) { row(it) }
        val pool =
            ThreadPoolTaskExecutor()
                .apply {
                    setWaitForTasksToCompleteOnShutdown(true)
                    initialize()
                }.also { pools += it }
        val service = service(pool = pool, self = blocking())

        service.recoverPendingAnalyses()

        assertThat(queued(pool)).isEqualTo(AnalysisProperties.Recovery().batch)
    }

    // --- the claim ---------------------------------------------------------

    @Test
    fun `two replicas recovering at once analyse each round once`() {
        repeat(40) { row(it) }
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val client =
            mock(AnalysisEngineClient::class.java).also {
                given(it.analyzeGame(nn(any(AnalyzeGameRequest::class.java)))).willAnswer { call ->
                    val round = call.getArgument<AnalyzeGameRequest>(0).fens.single()
                    calls.computeIfAbsent(round) { AtomicInteger() }.incrementAndGet()
                    AnalyzeGameResponse(engine = "test")
                }
            }
        val roomy = AnalysisProperties(recovery = AnalysisProperties.Recovery(batch = 1_000))
        val replicaPools = listOf(pool(), pool())
        val replicas =
            listOf("replica-a", "replica-b").mapIndexed { i, id ->
                val self = mock(GameAnalysisService::class.java)
                val service = service(replicaId = id, pool = replicaPools[i], self = self, client = client, properties = roomy)
                // The real run, claim and all. Only the reads and writes around
                // the engine call are stubbed: what is under test is who runs it.
                doAnswer { service.runAnalysis(it.getArgument(0)) }
                    .`when`(self)
                    .runAnalysis(nn(any(AnalyzeGameEvent::class.java)))
                given(self.loadInputs(nn(any(AnalyzeGameEvent::class.java)))).willAnswer {
                    val event = it.getArgument<AnalyzeGameEvent>(0)
                    GameAnalysisService.AnalysisInputs(
                        variant = "chess",
                        fens = listOf(event.gameId),
                        sans = listOf(""),
                        ucis = listOf("e2e4"),
                    )
                }
                service
            }
        val start = CountDownLatch(1)
        val boots = Executors.newFixedThreadPool(2)

        try {
            val passes =
                replicas.map { replica ->
                    boots.submit(
                        Callable {
                            start.await()
                            replica.recoverPendingAnalyses()
                        },
                    )
                }
            start.countDown()
            passes.forEach { it.get(30, TimeUnit.SECONDS) }
            replicaPools.forEach { it.shutdown() }
        } finally {
            boots.shutdownNow()
        }

        assertThat(calls.keys).hasSize(40)
        assertThat(calls.filterValues { it.get() != 1 }).isEmpty()
    }

    @Test
    fun `a claim held by an open transaction leaves the rival's claim with nothing`() {
        row(1)
        val claimed = CountDownLatch(1)
        val commit = CountDownLatch(1)
        val first = Executors.newSingleThreadExecutor()
        val rival = Executors.newSingleThreadExecutor()

        try {
            val a =
                first.submit<Int> {
                    tx().execute {
                        analyses.claim("eg529-1", 1, "replica-a", now).also {
                            claimed.countDown()
                            commit.await()
                        }
                    }
                }
            claimed.await(10, TimeUnit.SECONDS)
            val b = rival.submit<Int> { analyses.claim("eg529-1", 1, "replica-b", now) }
            awaitBlockedOnLock()
            commit.countDown()

            assertThat(a.get(10, TimeUnit.SECONDS)).isEqualTo(1)
            assertThat(b.get(10, TimeUnit.SECONDS)).isEqualTo(0)
        } finally {
            commit.countDown()
            first.shutdownNow()
            rival.shutdownNow()
        }

        assertThat(reload(1).status).isEqualTo(GameAnalysisStatus.RUNNING)
        assertThat(reload(1).claimedBy).isEqualTo("replica-a")
    }

    /** Until Postgres reports a session waiting on a row lock. */
    private fun awaitBlockedOnLock() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

        while (System.nanoTime() < deadline) {
            val waiting =
                jdbc.queryForObject(
                    "select count(*) from pg_stat_activity where wait_event_type = 'Lock' and query like '%update game_analyses%'",
                    Int::class.java,
                )

            if (waiting != null && waiting > 0) return

            Thread.sleep(20)
        }

        throw AssertionError("the rival claim never waited on the row lock")
    }

    // --- only the holder finishes the round --------------------------------

    private val claimA = AnalysisClaim(by = "replica-a", at = now.minus(Duration.ofMinutes(10)))

    @Test
    fun `a duplicate that fails leaves a READY round READY`() {
        // A's claim went stale, B took the round over and finished it; A's
        // engine call fails only now.
        row(1, status = GameAnalysisStatus.READY, claimedAt = now.minusSeconds(30), claimedBy = "replica-b")

        tx().executeWithoutResult { service().markFailed(AnalyzeGameEvent("eg529-1", 1), claimA) }

        assertThat(reload(1).status).isEqualTo(GameAnalysisStatus.READY)
        assertThat(reload(1).attempts).isZero()
    }

    @Test
    fun `a result from a claim that was taken over is dropped`() {
        row(1, status = GameAnalysisStatus.RUNNING, claimedAt = now.minusSeconds(30), claimedBy = "replica-b")
        val published = ConcurrentLinkedQueue<Any>()

        tx().executeWithoutResult {
            service(
                events = { published += it },
            ).store(AnalyzeGameEvent("eg529-1", 1), claimA, AnalyzeGameResponse(engine = "late"), listOf("fen"))
        }

        assertThat(reload(1).status).isEqualTo(GameAnalysisStatus.RUNNING)
        assertThat(reload(1).claimedBy).isEqualTo("replica-b")
        assertThat(reload(1).engine).isNull()
        assertThat(published).isEmpty()
    }

    @Test
    fun `the holder's result makes the round READY and announces it`() {
        row(1, status = GameAnalysisStatus.RUNNING, claimedAt = claimA.at, claimedBy = claimA.by)
        val published = ConcurrentLinkedQueue<Any>()

        tx().executeWithoutResult {
            service(
                events = { published += it },
            ).store(AnalyzeGameEvent("eg529-1", 1), claimA, AnalyzeGameResponse(engine = "test"), listOf("fen"))
        }

        assertThat(reload(1).status).isEqualTo(GameAnalysisStatus.READY)
        assertThat(reload(1).engine).isEqualTo("test")
        assertThat(reload(1).claimedBy).isEqualTo("replica-a")
        assertThat(published).containsExactly(GameAnalysisReadyEvent("eg529-1", 1))
    }

    @Test
    fun `the holder's failure makes the round FAILED and counts the try`() {
        row(1, status = GameAnalysisStatus.RUNNING, claimedAt = claimA.at, claimedBy = claimA.by)

        tx().executeWithoutResult { service().markFailed(AnalyzeGameEvent("eg529-1", 1), claimA) }

        assertThat(reload(1).status).isEqualTo(GameAnalysisStatus.FAILED)
        assertThat(reload(1).attempts).isEqualTo(1)
    }

    // --- what a pass picks up ----------------------------------------------

    @Test
    fun `a RUNNING round whose claim outlived the engine timeout is picked up, a fresh one is not`() {
        val properties = AnalysisProperties()
        val timeout = Duration.ofMillis(properties.gameRequestTimeoutMs.toLong()).plus(properties.recovery.claimGrace)
        row(1, status = GameAnalysisStatus.RUNNING, claimedAt = now.minus(timeout).minusSeconds(1), claimedBy = "dead")
        row(2, status = GameAnalysisStatus.RUNNING, claimedAt = now.minusSeconds(10), claimedBy = "busy")
        val handed = ConcurrentLinkedQueue<String>()
        val pool = pool()

        service(pool = pool, self = recording(handed)).recoverPendingAnalyses()
        pool.shutdown()

        assertThat(handed).containsExactly("eg529-1")
        assertThat(reload(1).status).isEqualTo(GameAnalysisStatus.PENDING)
        assertThat(reload(2).status).isEqualTo(GameAnalysisStatus.RUNNING)
        assertThat(reload(2).claimedBy).isEqualTo("busy")
    }

    @Test
    fun `with the anti-cheat off a round a player asked for recovers and an automatic one waits`() {
        row(1, source = GameAnalysisSource.ON_DEMAND)
        row(2, source = GameAnalysisSource.AUTOMATIC)
        row(3, source = null)
        val handed = ConcurrentLinkedQueue<String>()
        val pool = pool()

        service(pool = pool, self = recording(handed), antiCheat = AntiCheatProperties(enabled = false)).recoverPendingAnalyses()
        pool.shutdown()

        assertThat(handed).containsExactly("eg529-1")
        assertThat(reload(2).status).isEqualTo(GameAnalysisStatus.PENDING)
    }

    @Test
    fun `with the anti-cheat on every pending round recovers`() {
        row(1, source = GameAnalysisSource.ON_DEMAND)
        row(2, source = GameAnalysisSource.AUTOMATIC)
        row(3, source = null)
        val handed = ConcurrentLinkedQueue<String>()
        val pool = pool()

        service(pool = pool, self = recording(handed)).recoverPendingAnalyses()
        pool.shutdown()

        assertThat(handed).containsExactlyInAnyOrder("eg529-1", "eg529-2", "eg529-3")
    }

    @Test
    fun `a claim's time survives the round trip through the row`() {
        // The holder check compares the claim it remembers with the row's;
        // Postgres keeps microseconds, so the run truncates before it claims.
        val at = Instant.parse("2026-10-08T12:00:00.123456789Z").truncatedTo(ChronoUnit.MICROS)
        row(1)

        assertThat(analyses.claim("eg529-1", 1, "replica-a", at)).isEqualTo(1)
        assertThat(reload(1).claimedAt).isEqualTo(at)
    }
}
