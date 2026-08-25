package com.playchess2earn.chess.shared.maintenance

import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.stereotype.Component


/**
 * The maintenance wall for the realtime side.
 *
 * [MaintenanceInterceptor] only sees HTTP, so without this a player sitting in a
 * game would be the last to know the platform went down: their socket stays up,
 * their moves appear to be accepted, and they learn the truth only once enough
 * REST calls have failed for the client to start counting. Refusing here means
 * the socket says so at once.
 *
 * CONNECT and SEND are refused; SUBSCRIBE and delivery are not. A client already
 * attached may still RECEIVE — that is how it gets the last frames of whatever
 * was in flight — but it may not act, which is what "the platform is down"
 * actually means.
 */
@Component
class MaintenanceChannelInterceptor(
    private val policy: MaintenancePolicy,
) : ChannelInterceptor {
    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*> {
        val command = StompHeaderAccessor.wrap(message).command

        if (command != StompCommand.CONNECT && command != StompCommand.SEND) return message

        if (!policy.isUnderMaintenance()) return message

        // A STOMP ERROR frame carrying the same code the REST side uses, so the
        // client branches on one value however it found out.
        throw MessageDeliveryException(message, MAINTENANCE_MESSAGE)
    }

    private companion object {
        const val MAINTENANCE_MESSAGE = "MAINTENANCE: the platform is down for scheduled maintenance"
    }
}
