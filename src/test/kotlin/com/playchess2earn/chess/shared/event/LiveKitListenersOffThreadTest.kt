package com.playchess2earn.chess.shared.event

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.shared.config.AsyncConfig
import com.playchess2earn.chess.shared.web.StompPushes
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.invocation.InvocationOnMock
import org.slf4j.LoggerFactory
import org.springframework.boot.test.context.assertj.AssertableApplicationContext
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.modulith.events.config.EnablePersistentDomainEvents
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * No frame waits for LiveKit (EG-524).
 *
 * The four video listeners ran where their event was published: on the thread
 * that commits a game's ending, before the frame that tells the table, and
 * for a rematch -- published outside a transaction -- on the STOMP inbound
 * thread, before the START frame. Each LiveKit call is three attempts with
 * backoff, so a LiveKit that hung held those frames for the full client
 * timeouts. They now run on `livekitExecutor`: one thread, so the calls of a
 * game keep the order they were published in -- the room before its
 * recording, the recording stopped before the room is deleted.
 *
 * Checked with Modulith's own machinery, as StompPushPublicationTest does: its
 * multicaster, its registry and the advisor that marks a publication complete,
 * around the real listener and the real pools, over an outbox in memory. The
 * LiveKit side is two mocks that record every call, whatever it is named.
 */
class LiveKitListenersOffThreadTest {
    private val trail = CopyOnWriteArrayList<String>()
    private val threads = CopyOnWriteArrayList<String>()
    private val answered = CountDownLatch(1)
    private val entered = CountDownLatch(1)

    /** LiveKit as a wedged server: every call waits for the test to answer it. */
    private val hung: (String) -> Unit = {
        entered.countDown()
        answered.await(HUNG_MS, TimeUnit.MILLISECONDS)
    }

    /** How LiveKit answers a call, given the call's name ("livekit g1"). */
    private var answer: (String) -> Unit = hung

    private val liveKit = mock(LiveKitService::class.java) { call -> record("livekit", call) }
    private val recordings = mock(RecordingService::class.java) { call -> record("recording", call) }
    private val pushes = mock(StompPushes::class.java) { call -> record("push", call) }

    private val runner =
        ApplicationContextRunner()
            .withUserConfiguration(Outbox::class.java, AsyncConfig::class.java)
            .withBean(AfterCommitListener::class.java, {
                AfterCommitListener(mock(EmailService::class.java), liveKit, recordings, pushes)
            })

    private val appender = ListAppender<ILoggingEvent>()
    private val configLog = LoggerFactory.getLogger("com.playchess2earn.chess.shared.config") as Logger

    @BeforeEach
    fun captureLog() {
        appender.start()
        configLog.addAppender(appender)
    }

    @AfterEach
    fun answerLiveKit() {
        answered.countDown()
        configLog.detachAppender(appender)
    }

    @Test
    fun `a rematch's video events return at once, and their publications complete when LiveKit has answered`() {
        runner.run { context ->
            val outbox = context.getBean(InMemoryOutbox::class.java)

            // processInteraction publishes them outside a transaction, on the
            // STOMP inbound thread.
            assertThat(publishedWithin(context, CreateLiveKitRoomEvent(GAME, 2), StartRecordingEvent(GAME, 2)))
                .`as`("publishing returned with LiveKit not answering (trail %s)", trail)
                .isTrue()
            assertThat(entered.await(DUE_MS, TimeUnit.MILLISECONDS)).`as`("the room was asked for").isTrue()
            assertThat(outbox.findIncompletePublications())
                .`as`("publications while LiveKit has not answered")
                .hasSize(2)

            answered.countDown()

            awaitUntil { outbox.findIncompletePublications().isEmpty() }
            assertThat(outbox.findIncompletePublications()).`as`("publications once LiveKit answered").isEmpty()
            assertThat(threads).`as`("where LiveKit was called").allMatch { it.startsWith("livekit-") }
        }
    }

    @Test
    @GameRule("GR-FRAME-14")
    fun `a game's ending is told while LiveKit has not answered`() {
        runner.run { context ->
            val transactions = TransactionTemplate(context.getBean(PlatformTransactionManager::class.java))
            val ending =
                thread(name = "ending") {
                    transactions.executeWithoutResult {
                        // cleanUp, then the terminal frame, in the ending's transaction.
                        context.publishEvent(StopRecordingEvent(GAME, 1))
                        context.publishEvent(DeleteLiveKitRoomEvent(GAME, 1))
                        context.publishEvent(StompSendEvent("/topic/game/$GAME", "CHECKMATE"))
                    }
                }

            ending.join(DUE_MS)

            assertThat(ending.isAlive).`as`("the ending's commit is still in LiveKit (trail %s)", trail).isFalse()
            assertThat(trail).`as`("the terminal frame").anyMatch { it.startsWith("push publish") }

            // Before the context closes: the pool waits for a running call.
            answered.countDown()
        }
    }

    @Test
    fun `a game's video calls keep their order while another game's run alongside`() {
        // Game ga's room calls are slow and everything else is quick: any
        // second thread, once gb's quick calls have freed it, starts ga's
        // recording while ga's room is still being made.
        answer = { name -> Thread.sleep(if (name == "livekit ga") SLOW_CALL_MS else QUICK_CALL_MS) }

        runner.run { context ->
            val transactions = TransactionTemplate(context.getBean(PlatformTransactionManager::class.java))
            val together = CyclicBarrier(2)
            val games =
                listOf("ga", "gb").map { game ->
                    thread(name = "game-$game") {
                        together.await()
                        context.publishEvent(CreateLiveKitRoomEvent(game, 1))
                        context.publishEvent(StartRecordingEvent(game, 1))
                        transactions.executeWithoutResult {
                            context.publishEvent(StopRecordingEvent(game, 1))
                            context.publishEvent(DeleteLiveKitRoomEvent(game, 1))
                        }
                    }
                }

            games.forEach { it.join(DUE_MS) }
            awaitUntil { trail.count { it.endsWith(" done") } == 8 }

            listOf("ga", "gb").forEach { game ->
                val calls = trail.filter { it.contains(" $game ") && (it.startsWith("livekit") || it.startsWith("recording")) }

                assertThat(calls)
                    .`as`("game %s, each call begun only after the one before it was done", game)
                    .containsExactly(
                        "livekit $game begin",
                        "livekit $game done",
                        "recording $game begin",
                        "recording $game done",
                        "recording $game begin",
                        "recording $game done",
                        "livekit $game begin",
                        "livekit $game done",
                    )
            }
        }
    }

    @Test
    fun `a full LiveKit pool refuses a call with a WARN, and leaves its publication for the resubmission job`() {
        runner.withPropertyValues("livekit.executor.queue-capacity=1").run { context ->
            val outbox = context.getBean(InMemoryOutbox::class.java)

            // One call running, one waiting: the pool is full.
            assertThat(publishedWithin(context, CreateLiveKitRoomEvent("g1", 1))).isTrue()
            assertThat(entered.await(DUE_MS, TimeUnit.MILLISECONDS)).isTrue()
            assertThat(publishedWithin(context, CreateLiveKitRoomEvent("g2", 1))).isTrue()

            assertThat(publishedWithin(context, CreateLiveKitRoomEvent("g3", 1)))
                .`as`("the refused call came back to the publisher as an exception, or held it")
                .isTrue()
            assertThat(warnings()).`as`("WARNs").anyMatch { it.contains("livekitExecutor") }

            answered.countDown()

            awaitUntil { outbox.findIncompletePublications().size == 1 }
            assertThat(outbox.findIncompletePublications().map { it.event })
                .`as`("left for the resubmission job")
                .containsExactly(CreateLiveKitRoomEvent("g3", 1))
        }
    }

    private fun record(
        target: String,
        call: InvocationOnMock,
    ): Any? {
        if (call.method.declaringClass == Any::class.java) return RETURNS_DEFAULTS.answer(call)

        val game = call.arguments.firstOrNull { it is String } ?: "-"
        val name = "$target $game"

        if (target == "push") {
            trail.add("push ${call.method.name}")

            return null
        }

        trail.add("$name begin")
        threads.add(Thread.currentThread().name)
        answer(name)
        trail.add("$name done")

        return null
    }

    /** Publishes the events on a thread of their own; true if publishing returned in time and threw nothing. */
    private fun publishedWithin(
        context: AssertableApplicationContext,
        vararg events: Any,
    ): Boolean {
        var thrown: Throwable? = null
        val publisher =
            thread(name = "stomp-inbound") {
                try {
                    events.forEach { context.publishEvent(it) }
                } catch (e: Throwable) {
                    thrown = e
                }
            }

        publisher.join(DUE_MS)

        return !publisher.isAlive && thrown == null
    }

    private fun awaitUntil(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + HUNG_MS

        while (!condition() && System.currentTimeMillis() < until) Thread.sleep(10)
    }

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnablePersistentDomainEvents
    class Outbox {
        @Bean
        fun eventPublicationRepository() = InMemoryOutbox()

        @Bean
        fun transactionManager(): PlatformTransactionManager = NoTransactions()
    }

    private companion object {
        const val GAME = "g1"

        /** Far more than publishing ever takes. */
        const val DUE_MS = 1_000L

        /** A LiveKit that never answers, cut short so a red run ends. */
        const val HUNG_MS = 10_000L

        const val SLOW_CALL_MS = 300L

        const val QUICK_CALL_MS = 20L
    }
}
