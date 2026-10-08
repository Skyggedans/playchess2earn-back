package com.playchess2earn.chess.shared.web

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.converter.MappingJackson2MessageConverter
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.stomp.StompBrokerRelayMessageHandler
import org.springframework.messaging.support.ExecutorSubscribableChannel
import java.net.ServerSocket
import java.time.Clock

/**
 * The relay while Artemis is away (EG-509): Spring's own
 * [StompBrokerRelayMessageHandler], started against a port nobody listens on,
 * so its system session never connects and it refuses every publication the
 * way it does on a failover, failback or balancer restart -- "Message broker
 * not active".
 *
 * [pushes] is the app's [StompPushes] over it, counting into [registry]. A
 * subscriber's own socket refuses its frames too ([refusingOutbound]), as a
 * saturated client outbound executor does.
 *
 * One relay per test JVM, never stopped: it never connects, its threads are
 * daemons, and a stop waits out Netty's two-second quiet period.
 */
class BrokerDown(
    val clock: Clock = Clock.systemUTC(),
) {
    val template: SimpMessagingTemplate get() = relayed

    val registry = SimpleMeterRegistry()

    val pushes = StompPushes(template, refusingOutbound, registry, clock)

    /** Every frame [pushes] counted as dropped, whatever the reason. */
    fun dropped(): Double = registry.find(DROPPED).counters().sumOf { it.count() }

    /** The frames [pushes] counted as dropped for [reason]. */
    fun dropped(reason: String): Double =
        registry
            .find(DROPPED)
            .tag("reason", reason)
            .counters()
            .sumOf { it.count() }

    companion object {
        const val DROPPED = "pc2e.stomp.push.dropped"

        /** A subscriber's socket that takes nothing, as a saturated outbound executor. */
        val refusingOutbound =
            object : MessageChannel {
                override fun send(
                    message: Message<*>,
                    timeout: Long,
                ): Boolean = throw MessageDeliveryException(message, "the session's outbound executor rejected it")
            }

        private val brokerChannel = ExecutorSubscribableChannel()

        private val relayed: SimpMessagingTemplate by lazy {
            StompBrokerRelayMessageHandler(
                ExecutorSubscribableChannel(),
                ExecutorSubscribableChannel(),
                brokerChannel,
                listOf("/topic"),
            ).apply {
                relayHost = "127.0.0.1"
                relayPort = ServerSocket(0).use { it.localPort }
                start()
            }

            SimpMessagingTemplate(brokerChannel).apply {
                messageConverter = MappingJackson2MessageConverter().apply { objectMapper = jacksonObjectMapper() }
            }
        }
    }
}
