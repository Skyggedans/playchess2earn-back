package com.playchess2earn.chess.shared.config

import com.playchess2earn.chess.presence.UserActivityInterceptor
import com.playchess2earn.chess.shared.maintenance.MaintenanceChannelInterceptor
import com.playchess2earn.chess.shared.web.CorsProperties
import com.playchess2earn.chess.shared.web.StompRelayProperties
import com.playchess2earn.chess.shared.web.WebSocketConfig
import com.playchess2earn.chess.shared.web.WebSocketHandshakeHandler
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.mockito.Mockito.mock
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Every `@Scheduled` job of a replica used to run on one thread (EG-520):
 * two `TaskScheduler` beans and none named `taskScheduler` sent Spring to its
 * single-threaded fallback, so a collusion scan that ran for five minutes
 * after boot stopped that replica's flags, first-move voids and forfeits for
 * as long. Here the jobs are test beans and the schedulers the app's own.
 */
@Timeout(30)
class SchedulingConfigTest {
    /** What ChessApplication switches on. */
    @Configuration
    @EnableScheduling
    class Scheduling

    /** A job stuck on the shared pool, and another one there that must keep its beat. */
    class StuckAndSteady {
        val stuckOn: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val steadyTicks = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        @Scheduled(fixedRate = 100)
        fun stuck() {
            stuckOn += Thread.currentThread().name
            started.countDown()
            release.await(STUCK_FOR_SECONDS, TimeUnit.SECONDS)
        }

        @Scheduled(fixedRate = 50)
        fun steady() {
            steadyTicks.incrementAndGet()
        }
    }

    /** Two jobs that take the whole shared pool of two, and a realtime one beside them. */
    class FullPoolAndRealtime {
        val stuckOn: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val realtimeOn: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)

        @Scheduled(fixedRate = 100)
        fun first() = stuck()

        @Scheduled(fixedRate = 100)
        fun second() = stuck()

        @Scheduled(fixedRate = 50, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
        fun realtime() {
            realtimeOn += Thread.currentThread().name
        }

        private fun stuck() {
            stuckOn += Thread.currentThread().name
            started.countDown()
            release.await(STUCK_FOR_SECONDS, TimeUnit.SECONDS)
        }
    }

    /** A job still running when the replica shuts down -- a withdrawal between its broadcast and its save. */
    class RunningAtShutdown {
        val runs = AtomicInteger()
        val started = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)
        val finished = AtomicBoolean(false)

        @Scheduled(fixedRate = 50)
        fun run() {
            if (runs.incrementAndGet() > 1) return

            started.countDown()

            try {
                Thread.sleep(RUNNING_FOR_MS)
                finished.set(true)
            } catch (_: InterruptedException) {
                interrupted.set(true)
            }
        }
    }

    /** A job on the default scheduler, to see which thread runs it. */
    class OnDefault {
        val ranOn: MutableList<String> = Collections.synchronizedList(mutableListOf())

        @Scheduled(fixedRate = 50)
        fun run() {
            ranOn += Thread.currentThread().name
        }
    }

    /** What [WebSocketConfig] needs to be built, none of it doing anything here. */
    @Configuration
    class WebSocketDependencies {
        @Bean
        fun corsProperties() = CorsProperties(subdomains = listOf("http://localhost"))

        @Bean
        fun relayProperties() = StompRelayProperties(enabled = false)

        @Bean
        fun handshakeHandler(): WebSocketHandshakeHandler = mock(WebSocketHandshakeHandler::class.java)

        @Bean
        fun maintenanceInterceptor(): MaintenanceChannelInterceptor = mock(MaintenanceChannelInterceptor::class.java)

        @Bean
        fun activityInterceptor(): UserActivityInterceptor = mock(UserActivityInterceptor::class.java)
    }

    private val runner =
        ApplicationContextRunner().withUserConfiguration(Scheduling::class.java, SchedulingConfig::class.java)

    @Test
    fun `a job stuck on the shared pool does not hold back another job on it`() {
        runner.withBean(StuckAndSteady::class.java).run { context ->
            val jobs = context.getBean(StuckAndSteady::class.java)

            try {
                assertThat(jobs.started.await(5, TimeUnit.SECONDS)).isTrue()

                val before = jobs.steadyTicks.get()

                Thread.sleep(1_000)

                // Fifty milliseconds apart: about twenty ticks in that second on a
                // thread of their own, none on the stuck one.
                assertThat(jobs.steadyTicks.get() - before).isGreaterThanOrEqualTo(5)
                assertThat(jobs.stuckOn).allSatisfy { assertThat(it).startsWith("sched-") }
            } finally {
                jobs.release.countDown()
            }
        }
    }

    @Test
    fun `a realtime job keeps its beat while every shared thread is stuck`() {
        runner
            .withPropertyValues("scheduling.pool-size=2")
            .withBean(FullPoolAndRealtime::class.java)
            .run { context ->
                val jobs = context.getBean(FullPoolAndRealtime::class.java)

                try {
                    assertThat(jobs.started.await(5, TimeUnit.SECONDS)).isTrue()

                    val before = jobs.realtimeOn.size

                    Thread.sleep(1_000)

                    assertThat(jobs.realtimeOn.size - before).isGreaterThanOrEqualTo(5)
                    assertThat(jobs.realtimeOn.toList()).allSatisfy { assertThat(it).startsWith("rt-") }
                    assertThat(jobs.stuckOn.toList()).allSatisfy { assertThat(it).startsWith("sched-") }
                } finally {
                    jobs.release.countDown()
                }
            }
    }

    @Test
    fun `a job running at shutdown is left to finish, and nothing new starts`() {
        runner.withBean(RunningAtShutdown::class.java).run { context ->
            val job = context.getBean(RunningAtShutdown::class.java)

            assertThat(job.started.await(5, TimeUnit.SECONDS)).isTrue()

            context.close()

            assertThat(job.interrupted).isFalse()
            assertThat(job.finished).isTrue()

            val runs = job.runs.get()

            Thread.sleep(300)

            assertThat(job.runs.get()).isEqualTo(runs)
        }
    }

    @Test
    fun `beside the WebSocket config the default scheduler is the shared pool, and the heartbeat is no bean`() {
        WebApplicationContextRunner()
            .withUserConfiguration(
                Scheduling::class.java,
                SchedulingConfig::class.java,
                WebSocketDependencies::class.java,
                WebSocketConfig::class.java,
            ).withBean(OnDefault::class.java)
            .run { context ->
                assertThat(context).hasNotFailed()

                // A TaskScheduler bean of its own made two with the broker's, none
                // named taskScheduler: Spring's single-thread fallback.
                assertThat(context.containsBean("heartBeatScheduler")).isFalse()

                val shared = context.getBean("taskScheduler", TaskScheduler::class.java)

                assertThat(shared).isInstanceOf(ThreadPoolTaskScheduler::class.java)
                assertThat((shared as ThreadPoolTaskScheduler).poolSize).isGreaterThan(1)

                val job = context.getBean(OnDefault::class.java)

                Thread.sleep(300)

                assertThat(job.ranOn.toList()).isNotEmpty().allSatisfy { assertThat(it).startsWith("sched-") }
            }
    }

    private companion object {
        /** Longer than any test waits, shorter than the class's timeout. */
        const val STUCK_FOR_SECONDS = 20L

        const val RUNNING_FOR_MS = 500L
    }
}
