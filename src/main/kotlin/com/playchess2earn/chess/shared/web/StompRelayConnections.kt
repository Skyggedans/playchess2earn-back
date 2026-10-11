package com.playchess2earn.chess.shared.web

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.messaging.simp.broker.AbstractBrokerMessageHandler
import org.springframework.messaging.simp.stomp.StompBrokerRelayMessageHandler
import org.springframework.stereotype.Component

/**
 * The connections this replica's STOMP relay holds to the broker, as the gauge
 * [METRIC] (EG-506).
 *
 * One per client session, plus the relay's own system session. In prod every
 * one of them passes the `artemis` balancer, which is sized for a number of
 * them across the cluster (artemis/lb.nginx.conf); the sum over the replicas
 * is what the `StompSessionsNearCeiling` alert watches. A replica on the
 * in-memory SimpleBroker has no relay, and no gauge.
 *
 * The brokers come as a list because Spring declares both broker beans and
 * leaves the one not in use null, which a list skips.
 */
@Component
class StompRelayConnections(
    registry: MeterRegistry,
    brokers: List<AbstractBrokerMessageHandler>,
) {
    init {
        for (relay in brokers.filterIsInstance<StompBrokerRelayMessageHandler>()) {
            Gauge
                .builder(METRIC, relay) { it.connectionCount.toDouble() }
                .description("TCP connections the STOMP relay holds to the broker: one per client session, plus its own")
                .strongReference(true)
                .register(registry)
        }
    }

    companion object {
        const val METRIC = "pc2e.stomp.relay.connections"
    }
}
