package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.messaging.MessageChannel
import org.springframework.stereotype.Component

/**
 * Closes the STOMP sockets of revoked auth sessions (EG-537).
 */
@Component
class RevokedSockets(
    private val sessions: StompSessions,
    private val tokenDenylistService: TokenDenylistService,
    @Qualifier("clientOutboundChannel") private val clientOutboundChannel: MessageChannel,
) {
    /** Every socket this replica holds whose auth session is revoked by now. */
    fun closeRevoked() {
    }

    /** Every socket this replica holds that was opened with one of [authSessionIds]. */
    fun closeAuthSessions(authSessionIds: Collection<String>) {
    }

    /** Every socket of [userId] this replica holds, except those of the auth session [keep]. */
    fun closeUser(
        userId: Long,
        keep: String? = null,
    ) {
    }

    /** Tells the socket of [sessionId] its auth session is revoked, and closes it. */
    fun close(sessionId: String) {
    }

    companion object {
        /** The ERROR frame's `message` starts with it, as a maintenance refusal starts with `MAINTENANCE`. */
        const val SESSION_REVOKED = "SESSION_REVOKED"
    }
}
