package com.playchess2earn.chess.game

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.time.Duration

/**
 * A loss on the clock is one of three things: a player who ran out of time
 * playing, a player whose client froze with plenty of time left (9je9uqI5:
 * ~154 s on the clock, not one move, session alive), or a player who was gone
 * and whom the disconnect forfeit should have caught first. The counter
 * tells them apart; only the second is worth a warning.
 */
class GameTimeoutMetricsTest {
    private val registry = SimpleMeterRegistry()
    private val metrics = GameTimeoutMetrics(registry, GameTimeoutProperties(frozenClock = Duration.ofSeconds(60)))

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(GameTimeoutMetrics::class.java) as Logger

    @BeforeEach
    fun setUp() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
    }

    private fun count(kind: String) = registry.counter("pc2e.game.timeouts", "kind", kind).count()

    private fun timeout(
        loserClockMs: Int,
        isLoserConnected: Boolean = true,
    ) = GameTimeout(
        gameId = "9je9uqI5",
        roundNumber = 2,
        loserSide = GameSide.WHITE,
        loserClockMs = loserClockMs,
        silentMs = 155_000,
        isLoserConnected = isLoserConnected,
    )

    private fun warnings() = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    @Test
    fun `every series exists at zero before the first timeout`() {
        // `increase()` has no baseline for a series that appears on its first
        // event, and Prometheus refuses a second registration under the same
        // name with a different tag-key set. Both settled at construction.
        val meters = registry.find("pc2e.game.timeouts").counters()

        assertThat(meters.map { it.id.getTag("kind") }).containsExactlyInAnyOrder("clock", "frozen", "offline")
        assertThat(meters.map { it.count() }).containsOnly(0.0)
    }

    @Test
    fun `a player with plenty of time and a live session who never moved is a frozen client`() {
        metrics.record(timeout(loserClockMs = 154_000))

        assertThat(count("frozen")).isEqualTo(1.0)
        assertThat(count("clock")).isZero()
        assertThat(count("offline")).isZero()
        assertThat(warnings()).singleElement().asString().contains("9je9uqI5", "WHITE", "154000", "frozen client")
    }

    @Test
    fun `a player who ran out of time playing is not`() {
        metrics.record(timeout(loserClockMs = 3_000))

        assertThat(count("clock")).isEqualTo(1.0)
        assertThat(count("frozen")).isZero()
        assertThat(warnings()).isEmpty()
        assertThat(appender.list.filter { it.level == Level.INFO }).hasSize(1)
    }

    @Test
    fun `a player with plenty of time and no session is counted apart`() {
        // The disconnect forfeit should have taken this one first; a count
        // here is the two paths disagreeing, which is worth seeing on its own.
        metrics.record(timeout(loserClockMs = 154_000, isLoserConnected = false))

        assertThat(count("offline")).isEqualTo(1.0)
        assertThat(count("frozen")).isZero()
        assertThat(warnings()).isEmpty()
    }

    @Test
    fun `the threshold itself counts as plenty`() {
        metrics.record(timeout(loserClockMs = 60_000))

        assertThat(count("frozen")).isEqualTo(1.0)
    }
}
