package com.playchess2earn.chess.shared.web

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.MutableClock
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.converter.MessageConversionException
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.broker.BrokerAvailabilityEvent
import java.time.Duration
import java.time.Instant

/**
 * What happens to a frame that cannot go out (EG-509).
 *
 * A push is worth something only now: a client that misses one is
 * disconnected at that moment and re-reads its state when it reconnects. So a
 * refused delivery is dropped, counted and warned about, at most once every
 * 10 s per replica, and the caller goes on. A failure that is not a refused
 * delivery is a bug and is thrown.
 */
class StompPushesTest {
    private val clock = MutableClock(Instant.parse("2026-10-08T12:00:00Z"))
    private val broker = BrokerDown(clock)

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(StompPushes::class.java) as Logger

    @BeforeEach
    fun captureLog() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun releaseLog() {
        logger.detachAppender(appender)
    }

    @Test
    fun `a frame the broker refuses is dropped, counted and warned about, and the caller goes on`() {
        assertThatCode { broker.pushes.publish("/topic/game/g1/presence", PRESENCE) }.doesNotThrowAnyException()

        assertThat(broker.dropped(StompPushes.BROKER_UNAVAILABLE)).isEqualTo(1.0)
        assertThat(warnings()).singleElement().satisfies({
            assertThat(it).contains("/topic/game/g1/presence", StompPushes.BROKER_UNAVAILABLE, "Message broker not active")
        })
    }

    @Test
    fun `refused while the broker was said to be up, it is a failed delivery`() {
        // The relay announced the broker, and the send failed all the same: a
        // forward that broke on the wire, not an outage the relay knows of.
        broker.pushes.onBrokerAvailability(BrokerAvailabilityEvent(true, this))

        broker.pushes.publish("/topic/game/g1/presence", PRESENCE)

        assertThat(broker.dropped(StompPushes.DELIVERY_FAILED)).isEqualTo(1.0)
        assertThat(broker.dropped(StompPushes.BROKER_UNAVAILABLE)).isZero()
    }

    @Test
    fun `an answer the subscriber's socket refuses is dropped and counted, whatever the broker is doing`() {
        assertThatCode { broker.pushes.reply("/topic/game/g1", PRESENCE, subscription()) }.doesNotThrowAnyException()

        assertThat(broker.dropped(StompPushes.DELIVERY_FAILED)).isEqualTo(1.0)
        assertThat(warnings()).hasSize(1)
    }

    @Test
    fun `within 10 s of a warning a drop is only counted, and the next warning says how many it left out`() {
        broker.pushes.publish("/topic/game/g1/presence", PRESENCE)

        clock.advance(Duration.ofSeconds(5))
        broker.pushes.publish("/topic/game/g2/presence", PRESENCE)
        broker.pushes.publish("/topic/game/g3/presence", PRESENCE)

        assertThat(broker.dropped()).isEqualTo(3.0)
        assertThat(warnings()).hasSize(1)

        clock.advance(Duration.ofSeconds(5))
        broker.pushes.publish("/topic/game/g4/presence", PRESENCE)

        assertThat(broker.dropped()).isEqualTo(4.0)
        assertThat(warnings()).hasSize(2)
        assertThat(warnings().last()).contains("/topic/game/g4/presence", "2 more")
    }

    @Test
    fun `a frame that goes out is neither counted nor warned about`() {
        val sent = mutableListOf<Message<*>>()
        val pushes = StompPushes(SimpMessagingTemplate(recording(sent)), recording(sent), SimpleMeterRegistry(), clock)

        pushes.publish("/topic/game/g1/presence", PRESENCE)
        pushes.reply("/topic/game/g1", PRESENCE, subscription())

        assertThat(sent).hasSize(2)
        assertThat(warnings()).isEmpty()
    }

    @Test
    fun `a payload the converter cannot write is a bug, and it is thrown`() {
        assertThatThrownBy { broker.pushes.publish("/topic/game/g1/presence", Unwritable()) }
            .isInstanceOf(MessageConversionException::class.java)

        assertThat(broker.dropped()).isZero()
        assertThat(warnings()).isEmpty()
    }

    @Test
    fun `a failure that is not a refused delivery is thrown`() {
        val broken =
            object : MessageChannel {
                override fun send(
                    message: Message<*>,
                    timeout: Long,
                ): Boolean = throw IllegalStateException("a bug in the channel")
            }
        val pushes = StompPushes(SimpMessagingTemplate(broken), broken, broker.registry, clock)

        assertThatThrownBy { pushes.publish("/topic/game/g1/presence", PRESENCE) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("a bug in the channel")
        assertThatThrownBy { pushes.reply("/topic/game/g1", PRESENCE, subscription()) }
            .isInstanceOf(IllegalStateException::class.java)

        assertThat(broker.dropped()).isZero()
    }

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    private fun subscription() =
        SimpMessageHeaderAccessor
            .create(SimpMessageType.MESSAGE)
            .apply {
                sessionId = "s1"
                subscriptionId = "sub-1"
                setLeaveMutable(true)
            }.messageHeaders

    private fun recording(sent: MutableList<Message<*>>) =
        object : MessageChannel {
            override fun send(
                message: Message<*>,
                timeout: Long,
            ): Boolean = sent.add(message)
        }

    /** Jackson reads the property, and the property throws. */
    private class Unwritable {
        @Suppress("unused")
        val value: String get() = error("unwritable")
    }

    private companion object {
        val PRESENCE = mapOf("wo" to true, "bo" to false)
    }
}
