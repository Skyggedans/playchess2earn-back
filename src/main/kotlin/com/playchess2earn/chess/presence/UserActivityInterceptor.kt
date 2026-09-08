package com.playchess2earn.chess.presence

import com.playchess2earn.chess.shared.security.UserPrincipal
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.stereotype.Component

/**
 * Stamps "this account did something just now" from the realtime channel.
 *
 * Nothing else knows: [OnlinePresenceService] tracks connect and disconnect, and
 * `user_presence.last_seen_at` is written by both — which makes it useless while
 * a session is open, as its own KDoc says. Without a separate activity stamp
 * there is no way to tell a player watching their clock from a tab that has been
 * forgotten since breakfast, and IDLE could never be produced.
 *
 * SEND and SUBSCRIBE only. Heartbeats are what a *connection* does, not what a
 * *person* does — counting them would make every open tab permanently active and
 * idle unreachable, which is the failure `UserActivityInterceptorTest` exists to
 * catch. CONNECT is already stamped by [OnlinePresenceService.markOnline].
 */
@Component
class UserActivityInterceptor(
    private val presenceService: OnlinePresenceService,
) : ChannelInterceptor {
    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*> {
        val accessor = StompHeaderAccessor.wrap(message)
        val command = accessor.command

        if (command != StompCommand.SEND && command != StompCommand.SUBSCRIBE) return message

        // The STOMP session's principal is the authentication token, the same
        // unwrapping WebSocketEventListener does.
        val principal = (accessor.user as? UsernamePasswordAuthenticationToken)?.principal

        (principal as? UserPrincipal)?.id?.let(presenceService::markActive)

        return message
    }
}
