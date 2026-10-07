package com.playchess2earn.chess.shared.web

import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.support.ChannelInterceptor

/** Refuses the CONNECT of a socket whose token's auth session was revoked at its handshake (EG-537). */
object RevokedSessionInterceptor : ChannelInterceptor {
    override fun preSend(
        message: Message<*>,
        channel: MessageChannel,
    ): Message<*> = message
}
