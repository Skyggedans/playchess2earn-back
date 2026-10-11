package com.playchess2earn.chess.shared.config

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.MutableClock
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.support.StaticListableBeanFactory
import java.time.Duration
import java.time.Instant
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A refusal is thrown as it always was, counted every time, and warned about
 * at most once per [CountedRefusal.WARN_EVERY], with the number refused since
 * the last warning (EG-525).
 */
class CountedRefusalTest {
    private val clock = MutableClock(Instant.parse("2026-10-11T10:00:00Z"))
    private val registry = SimpleMeterRegistry()
    private val pool = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, SynchronousQueue())

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(CountedRefusal::class.java) as Logger

    @BeforeEach
    fun captureLog() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
        pool.shutdown()
    }

    @Test
    fun `every refusal is thrown and counted, and warned about once a window, with the number refused since`() {
        val refusal = CountedRefusal("gameStartExecutor", registryOf(registry), clock)

        repeat(3) { assertThat(refuse(refusal)).isInstanceOf(RejectedExecutionException::class.java) }
        clock.advance(Duration.ofSeconds(9))
        refuse(refusal)

        assertThat(warnings()).`as`("WARNs inside the first window").hasSize(1)

        clock.advance(Duration.ofSeconds(1))
        refuse(refusal)

        assertThat(refused()).`as`("refusals counted").isEqualTo(5.0)
        assertThat(warnings()).`as`("WARNs").hasSize(2)
        assertThat(warnings().last()).`as`("the second WARN").contains("gameStartExecutor").contains("3 more refused")
    }

    @Test
    fun `with no meter registry a refusal is still thrown and warned about`() {
        val refusal = CountedRefusal("asyncExecutor", registryOf(null), clock)

        assertThat(refuse(refusal)).isInstanceOf(RejectedExecutionException::class.java)
        assertThat(warnings()).hasSize(1)
    }

    private fun refuse(refusal: CountedRefusal): Throwable? = catchThrowable { refusal.rejectedExecution({}, pool) }

    private fun refused(): Double =
        registry
            .find("pc2e.async.rejected")
            .tag("executor", "gameStartExecutor")
            .counter()
            ?.count() ?: 0.0

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    private fun registryOf(registry: MeterRegistry?): ObjectProvider<MeterRegistry> =
        StaticListableBeanFactory()
            .apply { if (registry != null) addBean("meterRegistry", registry) }
            .getBeanProvider(MeterRegistry::class.java)
}
