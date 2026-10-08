package com.playchess2earn.chess.shared.web

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mockingDetails
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.converter.SimpleMessageConverter
import org.springframework.messaging.simp.SimpMessagingTemplate
import java.time.Clock

/**
 * The app's [StompPushes] over [template], for a test that watches what a
 * caller publishes. Answers go to [outbound], which takes everything unless
 * the test hands it a channel of its own. A mocked [template] is given a
 * converter, which the answers' template copies from it.
 */
fun pushesOver(
    template: SimpMessagingTemplate,
    outbound: MessageChannel = acceptingEverything,
): StompPushes {
    if (mockingDetails(template).isMock) {
        given(template.messageConverter).willReturn(SimpleMessageConverter())
    }

    return StompPushes(template, outbound, SimpleMeterRegistry(), Clock.systemUTC())
}

private val acceptingEverything =
    object : MessageChannel {
        override fun send(
            message: Message<*>,
            timeout: Long,
        ): Boolean = true
    }
