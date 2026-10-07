package com.playchess2earn.chess.shared.web

import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ChannelInterceptor

/**
 * Refuses the CONNECT of a socket whose token's auth session was already
 * revoked at its handshake (EG-537): a client that slept through the revoke,
 * reconnecting with the token it had.
 *
 * The handshake leaves such a socket a guest (EG-535) and marks it. Left a
 * guest, its client would be refused its own topics and reconnect with the
 * same token every few seconds, for as long as the token lasts; told
 * SESSION_REVOKED, it signs out.
 *
 * Refused here, on the thread that reads the CONNECT and before the broker
 * sees it, so the ERROR is the only frame the socket gets. Sent after
 * CONNECTED instead, the ERROR raced the CONNECTED frame still being written,
 * waited in the session's buffer, and was dropped by the close that follows
 * it: the client saw a close with no reason (found on the EG-503 stand).
 */
object RevokedSessionInterceptor : ChannelInterceptor {
    override fun preSend(
        message: Message<*>,
        channel: MessageChannel,
    ): Message<*> {
        if (StompHeaderAccessor.wrap(message).command != StompCommand.CONNECT) return message

        val handshake = SimpMessageHeaderAccessor.getSessionAttributes(message.headers)

        if (handshake?.get(WebSocketHandshakeHandler.AUTH_SESSION_REVOKED_ATTRIBUTE) != true) return message

        // The ERROR frame's message, as the maintenance wall's refusal carries its code.
        throw MessageDeliveryException(message, RevokedSockets.MESSAGE)
    }
}
