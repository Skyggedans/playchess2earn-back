package com.playchess2earn.chess.shared.event

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.friend.FriendService
import com.playchess2earn.chess.game.GameLimitsProperties
import com.playchess2earn.chess.game.GameMapper
import com.playchess2earn.chess.game.GameMoveMapper
import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.game.ReferralPort
import com.playchess2earn.chess.game.ReputationPort
import com.playchess2earn.chess.game.RunningGamesService
import com.playchess2earn.chess.game.TournamentPort
import com.playchess2earn.chess.game.TrophyPort
import com.playchess2earn.chess.lobby.LobbyMapper
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.notification.NotificationDeliveries
import com.playchess2earn.chess.notification.NotificationMapper
import com.playchess2earn.chess.notification.NotificationRepository
import com.playchess2earn.chess.notification.NotificationService
import com.playchess2earn.chess.notification.push.PushService
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.config.AsyncConfig
import com.playchess2earn.chess.shared.config.room
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.invocation.InvocationOnMock
import org.slf4j.LoggerFactory
import org.springframework.boot.test.context.assertj.AssertableApplicationContext
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.task.TaskRejectedException
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.modulith.events.IncompleteEventPublications
import org.springframework.modulith.events.config.EnablePersistentDomainEvents
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import java.util.Optional
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * An arena's opening starts every board's game, however many boards open
 * together (EG-525).
 *
 * Each board the arena opens publishes one ready event, whose listener makes
 * the game ([GameService.onLobbyGameReadyToStart]), and one game-ready
 * notification per player ([NotificationService.onTournamentGameReady]).
 * Module listeners all ran on the shared `asyncExecutor`: ten threads and 25
 * waiting, about 35 tasks at once. A 30-board opening on the EG-503 stand was
 * refused 37 of its tasks; a refused game start left its board with no game,
 * its players busy, and its publication for the resubmission job five
 * minutes later.
 *
 * Checked with Modulith's own machinery, as LiveKitListenersOffThreadTest
 * does: its multicaster, its registry and the advisor that marks a publication
 * complete, around the real listeners and the real pools, over an outbox in
 * memory. Each listener's first read is a mock that holds it until the test
 * lets go, so every task of an opening is in a pool at once, as when the
 * boards commit milliseconds apart.
 */
class ArenaOpeningPoolsTest {
    private val held = CountDownLatch(1)

    /** The thread each game start ran on, one per board. */
    private val starts = CopyOnWriteArrayList<String>()

    /** The thread each game-ready notification ran on, one per player. */
    private val notices = CopyOnWriteArrayList<String>()

    private val games = mock(GameRepository::class.java) { call -> hold(call, starts) { true } }
    private val users = mock(UserRepository::class.java) { call -> hold(call, notices) { Optional.empty<Any>() } }

    private val runner =
        ApplicationContextRunner()
            .withUserConfiguration(Outbox::class.java, AsyncConfig::class.java)
            .withBean(GameService::class.java, { gameService() })
            .withBean(NotificationService::class.java, { notificationService() })

    private val appender = ListAppender<ILoggingEvent>()
    private val configLog = LoggerFactory.getLogger("com.playchess2earn.chess.shared.config") as Logger

    @BeforeEach
    fun captureLog() {
        appender.start()
        configLog.addAppender(appender)
    }

    @AfterEach
    fun letGo() {
        held.countDown()
        configLog.detachAppender(appender)
    }

    @Test
    fun `an opening of 60 boards in one commit starts every board's game, each on the game-start pool, refusing none`() {
        runner.run { context ->
            val outbox = context.getBean(InMemoryOutbox::class.java)

            inOneCommit(context) {
                (1..60).forEach { context.publishEvent(LobbyGameReadyToStartEvent("b$it")) }
            }

            held.countDown()
            awaitUntil { starts.size == 60 && outbox.findIncompletePublications().isEmpty() }

            assertThat(starts).`as`("games started").hasSize(60)
            assertThat(starts).`as`("where they started").allMatch { it.startsWith("gameStart-") }
            assertThat(outbox.findIncompletePublications()).`as`("publications left incomplete").isEmpty()
            assertThat(refused(context)).`as`("tasks refused").isZero()
        }
    }

    @Test
    fun `a board's game is started on the game-start pool, not the shared one`() {
        held.countDown()

        runner.run { context ->
            inOneCommit(context) { context.publishEvent(LobbyGameReadyToStartEvent("b1")) }

            awaitUntil { starts.size == 1 }

            assertThat(starts).singleElement().matches({ it.startsWith("gameStart-") }, "a game-start thread")
        }
    }

    @Test
    @GameRule("GR-PRES-16")
    fun `an opening of 100 boards, each in its own commit, starts every game and tells every player, refusing none`() {
        runner.run { context ->
            val outbox = context.getBean(InMemoryOutbox::class.java)

            // One transaction per board, as the arena opens them (EG-515).
            (1..100).forEach { board ->
                inOneCommit(context) {
                    context.publishEvent(LobbyGameReadyToStartEvent("b$board"))
                    context.publishEvent(TournamentGameReadyEvent(2L * board, "b$board"))
                    context.publishEvent(TournamentGameReadyEvent(2L * board + 1, "b$board"))
                }
            }

            held.countDown()
            awaitUntil { outbox.findIncompletePublications().isEmpty() && notices.size == 200 }

            assertThat(starts).`as`("games started").hasSize(100)
            assertThat(notices).`as`("players told").hasSize(200)
            assertThat(outbox.findIncompletePublications()).`as`("publications left incomplete").isEmpty()
            assertThat(refused(context)).`as`("tasks refused").isZero()
        }
    }

    @Test
    fun `a full game-start pool counts what it refuses, warns once, and leaves it for the resubmission job, which starts it there`() {
        runner
            .withPropertyValues("game.start-executor.pool-size=1", "game.start-executor.queue-capacity=1")
            .run { context ->
                val outbox = context.getBean(InMemoryOutbox::class.java)

                // b1 is started and held, b2 waits, b3 and b4 are refused.
                inOneCommit(context) {
                    (1..4).forEach { context.publishEvent(LobbyGameReadyToStartEvent("b$it")) }
                }

                assertThat(refused(context, GAME_START)).`as`("refusals counted").isEqualTo(2.0)
                assertThat(warnings().filter { it.contains(GAME_START) })
                    .`as`("WARNs, at most one per 10 s")
                    .hasSize(1)

                held.countDown()
                awaitUntil { outbox.findIncompletePublications().size == 2 }

                assertThat(outbox.findIncompletePublications().map { it.event })
                    .`as`("left for the resubmission job")
                    .containsExactlyInAnyOrder(LobbyGameReadyToStartEvent("b3"), LobbyGameReadyToStartEvent("b4"))

                // What EG-510's job does with them: a pass hands the pool no
                // more than it has room for, one here, and the next pass the
                // rest. Both in one pass raced the pool's only thread to the
                // queue's only place, and b4 was refused again whenever the
                // thread had not yet taken b3 off it (EG-551).
                assertThat(resubmitAsTheJobDoes(context)).`as`("handed over by the first pass").isEqualTo(1)
                awaitUntil { outbox.findIncompletePublications().size == 1 }

                assertThat(resubmitAsTheJobDoes(context)).`as`("handed over by the second pass").isEqualTo(1)
                awaitUntil { outbox.findIncompletePublications().isEmpty() }

                assertThat(outbox.findIncompletePublications()).`as`("left once resubmitted").isEmpty()
                assertThat(refused(context, GAME_START)).`as`("refusals, none of them a resubmission").isEqualTo(2.0)
                assertThat(starts).`as`("where every start ran").hasSize(4).allMatch { it.startsWith("gameStart-") }
            }
    }

    @ParameterizedTest
    @CsvSource(
        "asyncExecutor, async.executor.pool-size, async.executor.queue-capacity",
        "gameStartExecutor, game.start-executor.pool-size, game.start-executor.queue-capacity",
        "evaluationExecutor, analysis.evaluation-executor.max-pool-size, analysis.evaluation-executor.queue-capacity",
        "subscribeExecutor, websocket.subscribe-executor.max-pool-size, websocket.subscribe-executor.queue-capacity",
    )
    fun `a pool refuses a task as it always has, and counts it`(
        pool: String,
        threads: String,
        queue: String,
    ) {
        runner
            .withPropertyValues(
                "$threads=1",
                "$queue=1",
                "analysis.evaluation-executor.core-pool-size=1",
                "websocket.subscribe-executor.core-pool-size=1",
            ).run { context ->
                val executor = context.getBean(pool, ThreadPoolTaskExecutor::class.java)

                // One running, one waiting: the pool is full.
                repeat(2) { executor.execute { held.await(HELD_MS, TimeUnit.MILLISECONDS) } }

                val refusal = catchThrowable { executor.execute {} }

                assertThat(refusal).`as`("the refusal, thrown at the caller").isInstanceOf(TaskRejectedException::class.java)
                assertThat(refused(context, pool)).`as`("refusals counted").isEqualTo(1.0)

                held.countDown()
            }
    }

    /** The mock's answer: a listener's first read records its thread and waits for the test. */
    private fun hold(
        call: InvocationOnMock,
        threads: MutableList<String>,
        answer: () -> Any,
    ): Any? {
        if (call.method.name != "existsById" && call.method.name != "findById") return RETURNS_DEFAULTS.answer(call)

        threads.add(Thread.currentThread().name)
        held.await(HELD_MS, TimeUnit.MILLISECONDS)

        return answer()
    }

    /**
     * One pass of [EventPublicationResubmission] over the game starts: the
     * publications it takes, no more than [GAME_START] has room for. Returns
     * how many it handed over.
     */
    private fun resubmitAsTheJobDoes(context: AssertableApplicationContext): Int {
        var room = context.getBean(GAME_START, ThreadPoolTaskExecutor::class.java).room()
        var handed = 0

        context.getBean(IncompleteEventPublications::class.java).resubmitIncompletePublications {
            (room-- > 0).also { taken -> if (taken) handed++ }
        }

        return handed
    }

    private fun inOneCommit(
        context: AssertableApplicationContext,
        publish: () -> Unit,
    ) = TransactionTemplate(context.getBean(PlatformTransactionManager::class.java)).executeWithoutResult { publish() }

    private fun refused(
        context: AssertableApplicationContext,
        pool: String? = null,
    ): Double {
        val search = context.getBean(MeterRegistry::class.java).find(REFUSED)

        return (if (pool == null) search else search.tag("executor", pool)).counters().sumOf { it.count() }
    }

    private fun awaitUntil(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + HELD_MS

        while (!condition() && System.currentTimeMillis() < until) Thread.sleep(10)
    }

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    @Suppress("UNCHECKED_CAST")
    private fun gameService() =
        GameService(
            cacheManager = mock(CacheManager::class.java),
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = games,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = mock(GameRoundRepository::class.java),
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            maintenanceState = mock(MaintenanceStatePort::class.java),
            ratingService = mock(RatingService::class.java),
            redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = mock(UserService::class.java),
            lobbyService = mock(LobbyService::class.java),
            self = mock(GameService::class.java),
            lobbyRepository = mock(LobbyRepository::class.java),
            reputationPort = mock(ReputationPort::class.java),
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    private fun notificationService() =
        NotificationService(
            notificationMapper = mock(NotificationMapper::class.java),
            notificationRepository = mock(NotificationRepository::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            userService = mock(UserService::class.java),
            userRepository = users,
            lobbyRepository = mock(LobbyRepository::class.java),
            gameRepository = mock(GameRepository::class.java),
            lobbyService = mock(LobbyService::class.java),
            friendService = mock(FriendService::class.java),
            userSettingsRepository = mock(UserSettingsRepository::class.java),
            pushService = mock(PushService::class.java),
            notificationDeliveries = mock(NotificationDeliveries::class.java),
            webClientBaseUrl = "https://example.test",
            self = mock(NotificationService::class.java),
        )

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnablePersistentDomainEvents
    class Outbox {
        @Bean
        fun eventPublicationRepository() = InMemoryOutbox()

        @Bean
        fun transactionManager(): PlatformTransactionManager = NoTransactions()

        @Bean
        fun meterRegistry(): MeterRegistry = SimpleMeterRegistry()

        /** For `GameService`'s `@PersistenceContext`; nothing the listeners do here reaches it. */
        @Bean
        fun entityManagerFactory(): EntityManagerFactory = mock(EntityManagerFactory::class.java)
    }

    private companion object {
        const val GAME_START = "gameStartExecutor"
        const val REFUSED = "pc2e.async.rejected"

        /** Far longer than any of this takes; a listener held past it gives up, so a red run ends. */
        const val HELD_MS = 10_000L
    }
}
