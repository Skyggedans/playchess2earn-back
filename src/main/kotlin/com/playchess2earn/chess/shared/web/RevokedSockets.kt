package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Lazy
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.MessageBuilder
import org.springframework.stereotype.Component

/**
 * Closes the STOMP sockets of revoked auth sessions (EG-537).
 *
 * The handshake checks the denylist only when a socket opens (EG-535), so a
 * socket opened before the revoke kept its user for as long as it lived --
 * days, at times: the user's personal topics, and commands sent in their
 * name. Every socket this replica holds now carries the auth session its
 * token named ([StompSessions.Held.authSessionId]), and the socket of a
 * revoked one is closed:
 *
 *  - at once on the replica that handles the revoke ([closeAuthSessions],
 *    after the revoke commits);
 *  - by every replica's presence sweep, within one pass, whichever replica
 *    handled it ([closeRevoked]) -- each replica closes its own, so nothing
 *    has to cross between them;
 *  - and a socket whose token was already revoked at its handshake has its
 *    CONNECT refused the same way ([RevokedSessionInterceptor]).
 *
 * Closing is a STOMP ERROR frame whose message starts with [SESSION_REVOKED],
 * the way a maintenance refusal starts with `MAINTENANCE`: STOMP 1.2 closes
 * the connection after an ERROR, and Spring's handler does so whatever became
 * of the frame, so nothing here has to keep the sockets themselves. A bare
 * close would reach the client without a reason, and the client could not
 * tell a revoke from a dropped network: it would reconnect with the same
 * token every few seconds, for as long as the token lasts. The close is then
 * an ordinary disconnect for presence and the grace windows.
 *
 * The channel is injected lazily: `SessionService` needs this at its
 * creation, and the security configuration it is part of is itself made
 * while the broker's configuration, which owns the channel, is being made.
 * Eagerly, the application would not start.
 */
@Component
class RevokedSockets(
    private val sessions: StompSessions,
    private val tokenDenylistService: TokenDenylistService,
    @param:Lazy @param:Qualifier("clientOutboundChannel") private val clientOutboundChannel: MessageChannel,
) {
    private val log = LoggerFactory.getLogger(RevokedSockets::class.java)

    /**
     * Every socket this replica holds whose auth session is revoked by now.
     * One request to the denylist for all of them, and none when no socket
     * names an auth session.
     */
    fun closeRevoked() {
        val named = sessions.all().filter { it.authSessionId != null }
        val revoked = tokenDenylistService.revokedAmong(named.mapNotNull { it.authSessionId })

        named.filter { it.authSessionId in revoked }.forEach { close(it.sessionId) }
    }

    /**
     * Every socket this replica holds that was opened with one of
     * [authSessionIds], at once. The other replicas close theirs on their next
     * sweep, provided the sessions are on the denylist.
     */
    fun closeAuthSessions(authSessionIds: Collection<String>) {
        sessions.all().filter { it.authSessionId in authSessionIds }.forEach { close(it.sessionId) }
    }

    /**
     * Every socket of [userId] this replica holds, except those of the auth
     * session [keep], at once. Only this replica's: the other replicas close
     * a socket only once its auth session is on the denylist, and a socket
     * whose token names none (issued before sessions) only here.
     */
    fun closeUser(
        userId: Long,
        keep: String? = null,
    ) {
        sessions
            .all()
            .filter { it.userId == userId && (keep == null || it.authSessionId != keep) }
            .forEach { close(it.sessionId) }
    }

    /**
     * Tells the socket of [sessionId] its auth session is revoked, and so
     * closes it. A socket already gone takes nothing; a send that fails is
     * left to the next sweep, which finds the socket still held.
     */
    fun close(sessionId: String) {
        val frame =
            StompHeaderAccessor.create(StompCommand.ERROR).apply {
                this.sessionId = sessionId
                message = MESSAGE
            }

        try {
            log.info("Socket {}: its auth session is revoked, closing it", sessionId)

            val _ = clientOutboundChannel.send(MessageBuilder.createMessage(ByteArray(0), frame.messageHeaders))
        } catch (e: Exception) {
            log.warn("Socket {}: its auth session is revoked, but the close could not be sent: {}", sessionId, e.toString())
        }
    }

    companion object {
        /** The ERROR frame's `message` starts with it, as a maintenance refusal starts with `MAINTENANCE`. */
        const val SESSION_REVOKED = "SESSION_REVOKED"

        /** The whole message, here and at a refused CONNECT ([RevokedSessionInterceptor]). */
        internal const val MESSAGE = "$SESSION_REVOKED: this auth session was revoked"
    }
}
