package com.playchess2earn.chess.shared.event

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.shared.web.BrokerDown
import com.playchess2earn.chess.shared.web.StompPushes
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.slf4j.LoggerFactory

/**
 * The after-commit pushes while the relay has no broker (EG-509).
 *
 * Every push in the app that is not a template call of its own ends in one of
 * these two listeners, and with `fallbackExecution` a push published outside
 * a transaction runs right where it was published. Thrown, the refusal failed
 * the REST call after its change was made (matchmaking answered 500 with the
 * pairing in place) and left the event publication incomplete, for the next
 * boot to replay. A frame lost now is re-read by its client when it
 * reconnects, so the listener drops it, counts it and returns.
 */
class AfterCommitListenerTest {
    private val broker = BrokerDown()

    private val listener =
        AfterCommitListener(
            mock(EmailService::class.java),
            mock(LiveKitService::class.java),
            mock(RecordingService::class.java),
            broker.pushes,
        )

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
    fun `a room frame the broker refuses is dropped, warned about and counted, and the listener returns`() {
        assertThatCode { listener.onStompSend(StompSendEvent("/topic/game/g1/presence", mapOf("wo" to true))) }
            .doesNotThrowAnyException()

        assertThat(broker.dropped(StompPushes.BROKER_UNAVAILABLE)).isEqualTo(1.0)
        assertThat(warnings()).singleElement().satisfies({ assertThat(it).contains("/topic/game/g1/presence") })
    }

    @Test
    fun `a player's own frame the broker refuses is dropped, warned about and counted, and the listener returns`() {
        assertThatCode { listener.onStompSendToUser(StompSendToUserEvent("7", "/matchmaking", mapOf("phase" to "PROPOSED"))) }
            .doesNotThrowAnyException()

        assertThat(broker.dropped(StompPushes.BROKER_UNAVAILABLE)).isEqualTo(1.0)
        assertThat(warnings()).singleElement().satisfies({ assertThat(it).contains("/topic/user/7/matchmaking") })
    }

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }
}
