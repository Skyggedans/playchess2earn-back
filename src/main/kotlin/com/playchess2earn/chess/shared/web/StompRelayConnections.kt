package com.playchess2earn.chess.shared.web

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.messaging.simp.broker.AbstractBrokerMessageHandler
import org.springframework.stereotype.Component

/**
 * The connections this replica's STOMP relay holds to the broker, as the gauge
 * [METRIC] (EG-506).
 */
@Component
class StompRelayConnections(
    registry: MeterRegistry,
    brokers: List<AbstractBrokerMessageHandler>,
) {
    companion object {
        const val METRIC = "pc2e.stomp.relay.connections"
    }
}
