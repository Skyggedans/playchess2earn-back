package com.playchess2earn.chess.shared.web

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Lazy
import org.springframework.context.event.EventListener
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.MessageHeaders
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.broker.BrokerAvailabilityEvent
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

/**
 * Every frame this server sends a client goes out here, and goes out best
 * effort (EG-509).
 *
 * While the relay has no broker -- a failover, a failback, a restart of the
 * `artemis` balancer, about 5 s each -- it refuses every publication with
 * "Message broker not active". Thrown at the caller, that refusal answered a
 * REST call 500 after its change was made (matchmaking, with the pairing in
 * place), aborted a disconnect's handling, and left the event publication of
 * every after-commit push incomplete, for the next boot to replay.
 *
 * A frame is worth something only now. A client that misses one was
 * disconnected when it was sent -- the outage closes every client's socket --
 * and re-reads its state when it reconnects: the SUBSCRIBE answers, the
 * notifications kept in the database. So a refused delivery is dropped,
 * counted in `pc2e_stomp_push_dropped_total{reason}` and warned about at most
 * once every [WARN_EVERY] per replica, with the number left out since, and
 * the caller goes on. Nothing is queued or retried: a frame sent after the
 * reconnect would only repeat what the client already read.
 *
 * Only a refusal is dropped. Every way the broker or a channel refuses a
 * message reaches here as a [MessageDeliveryException]: the relay's own, a
 * forward the system session could not write, a channel's failed send. A
 * payload the converter cannot write is a bug, not an outage, and is thrown
 * like anything else.
 *
 * `StompPushBoundaryTest` keeps every template call in this class.
 */
@Component
class StompPushes(
    private val brokerMessagingTemplate: SimpMessagingTemplate,
    @param:Lazy @param:Qualifier("clientOutboundChannel") clientOutboundChannel: MessageChannel,
    registry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(StompPushes::class.java)

    // The broker template's converter: the same JSON the topic carries.
    private val replies =
        SimpMessagingTemplate(clientOutboundChannel).apply {
            messageConverter = brokerMessagingTemplate.messageConverter
        }

    private val dropped =
        listOf(BROKER_UNAVAILABLE, DELIVERY_FAILED).associateWith { reason ->
            Counter
                .builder(DROPPED)
                .description("STOMP frames dropped because their delivery was refused")
                .tag("reason", reason)
                .register(registry)
        }

    /**
     * As the relay last announced it; down until it says otherwise, as before
     * its system session connects. Read by [com.playchess2earn.chess.shared.event.EventPublicationResubmission],
     * which resubmits nothing a listener could only push into the void (EG-510).
     */
    val isBrokerAvailable: Boolean
        get() = brokerAvailable

    @Volatile
    private var brokerAvailable = false

    private val lastWarnedAt = AtomicLong(NEVER)
    private val leftOut = AtomicLong()

    /** To everyone subscribed to [destination], through the broker. */
    fun publish(
        destination: String,
        payload: Any,
    ) {
        try {
            brokerMessagingTemplate.convertAndSend(destination, payload)
        } catch (e: MessageDeliveryException) {
            dropped(destination, if (brokerAvailable) DELIVERY_FAILED else BROKER_UNAVAILABLE, e)
        }
    }

    /**
     * To the one subscription [headers] name, on this replica's own socket,
     * past the broker (EG-536). Refused only by that socket, never by an
     * outage of the broker.
     */
    fun reply(
        destination: String,
        payload: Any,
        headers: MessageHeaders,
    ) {
        try {
            replies.convertAndSend(destination, payload, headers)
        } catch (e: MessageDeliveryException) {
            dropped(destination, DELIVERY_FAILED, e)
        }
    }

    @EventListener
    fun onBrokerAvailability(event: BrokerAvailabilityEvent) {
        brokerAvailable = event.isBrokerAvailable
    }

    private fun dropped(
        destination: String,
        reason: String,
        refusal: MessageDeliveryException,
    ) {
        dropped.getValue(reason).increment()

        val now = clock.millis()
        val last = lastWarnedAt.get()

        // One warning per window across threads: whoever loses the swap counts.
        if ((last != NEVER && now - last < WARN_EVERY.toMillis()) || !lastWarnedAt.compareAndSet(last, now)) {
            leftOut.incrementAndGet()

            return
        }

        log.warn(
            "Dropped a push to {} ({}): {}. {} more dropped since the last warning; clients re-read their state when they reconnect",
            destination,
            reason,
            refusal.message,
            leftOut.getAndSet(0),
        )
    }

    companion object {
        /** Refused while the relay said the broker was away. */
        const val BROKER_UNAVAILABLE = "broker_unavailable"

        /** Refused for any other reason, or on the subscriber's own socket. */
        const val DELIVERY_FAILED = "delivery_failed"

        private const val DROPPED = "pc2e.stomp.push.dropped"
        private const val NEVER = Long.MIN_VALUE

        /** The longest a replica stays quiet about dropping frames while it keeps dropping them. */
        val WARN_EVERY: Duration = Duration.ofSeconds(10)
    }
}
