package com.playchess2earn.chess.shared.web

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Lazy
import org.springframework.context.event.EventListener
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageHeaders
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.broker.BrokerAvailabilityEvent
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * Every frame this server sends a client goes out here (EG-509).
 *
 * Scaffolding: it forwards to the templates exactly as their callers did.
 */
@Component
class StompPushes(
    private val brokerMessagingTemplate: SimpMessagingTemplate,
    @param:Lazy @param:Qualifier("clientOutboundChannel") clientOutboundChannel: MessageChannel,
    @Suppress("unused") registry: MeterRegistry,
    @Suppress("unused") private val clock: Clock,
) {
    // The broker template's converter: the same JSON the topic carries.
    private val replies =
        SimpMessagingTemplate(clientOutboundChannel).apply {
            messageConverter = brokerMessagingTemplate.messageConverter
        }

    /** To everyone subscribed to [destination], through the broker. */
    fun publish(
        destination: String,
        payload: Any,
    ) {
        brokerMessagingTemplate.convertAndSend(destination, payload)
    }

    /** To the one subscription [headers] name, on this replica's own socket, past the broker. */
    fun reply(
        destination: String,
        payload: Any,
        headers: MessageHeaders,
    ) {
        replies.convertAndSend(destination, payload, headers)
    }

    @EventListener
    fun onBrokerAvailability(
        @Suppress("unused") event: BrokerAvailabilityEvent,
    ) {
    }

    companion object {
        /** Refused while the relay said the broker was away. */
        const val BROKER_UNAVAILABLE = "broker_unavailable"

        /** Refused for any other reason, or on the subscriber's own socket. */
        const val DELIVERY_FAILED = "delivery_failed"
    }
}
