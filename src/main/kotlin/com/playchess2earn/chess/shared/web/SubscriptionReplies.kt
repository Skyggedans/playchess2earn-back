package com.playchess2earn.chess.shared.web

import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.stereotype.Component

/**
 * The answer to one SUBSCRIBE frame, for that subscription alone (EG-536).
 *
 * A client that subscribes to a room, or to its own topic, needs the state as
 * it stands; the room does not. Published to the topic, it sent every player
 * and spectator a full frame each time anybody opened the board or
 * reconnected, a guest included, and through the relay it crossed Artemis to
 * both replicas.
 *
 * This goes onto the client outbound channel with the subscriber's session
 * and subscription ids instead, the way Spring answers a `@SubscribeMapping`:
 * the broker never sees it, and the client reads it on the subscription it
 * asked on, as before. The subscribe event is handled on the replica that
 * holds the socket, so the session is always this replica's.
 */
@Component
class SubscriptionReplies(
    private val pushes: StompPushes,
) {
    fun send(
        sessionId: String,
        subscriptionId: String,
        destination: String,
        payload: Any,
    ) {
        val headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE)

        headers.sessionId = sessionId
        headers.subscriptionId = subscriptionId
        headers.setLeaveMutable(true)

        pushes.reply(destination, payload, headers.messageHeaders)
    }
}
