package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.RunningGamesService
import com.playchess2earn.chess.notification.NotificationService
import com.playchess2earn.chess.puzzle.PuzzleQueryService
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.SimpAttributes
import org.springframework.messaging.simp.SimpAttributesContextHolder
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.MessageBuilder
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.web.socket.messaging.SessionConnectedEvent
import java.security.Principal

/**
 * What a socket's CONNECTED does with what its handshake learned (EG-537).
 *
 * The handshake leaves the token's auth session in the socket's attributes,
 * which Spring hands the CONNECTED event: the session is held with it, so a
 * later revoke finds the socket. A token whose session was already revoked
 * at the handshake opens a guest's socket (EG-535), and that socket is told
 * so and closed at once: a client left a guest by a revoke it slept through
 * would otherwise reconnect every few seconds for as long as its token lasts,
 * each time refused its own topics.
 */
class SocketConnectedTest {
    private val sessionPresence = mock(SessionPresence::class.java)

    private val sent = mutableListOf<Message<*>>()

    private val outbound =
        object : MessageChannel {
            override fun send(
                message: Message<*>,
                timeout: Long,
            ): Boolean = sent.add(message)
        }

    private val listener =
        WebSocketEventListener(
            mock(ControllerAdvice::class.java),
            mock(NotificationService::class.java),
            mock(GameService::class.java),
            mock(RunningGamesService::class.java),
            mock(GamePresenceService::class.java),
            sessionPresence,
            mock(PuzzleQueryService::class.java),
            mock(TournamentQueryService::class.java),
            mock(SubscriptionReplies::class.java),
            RevokedSockets(StompSessions(), mock(TokenDenylistService::class.java), outbound),
        )

    private val principal =
        UserPrincipal(User(id = 7L, email = "u7@example.com", nickname = "u7", roles = listOf(UserRole.USER)))

    private val user = UsernamePasswordAuthenticationToken(principal, "", principal.authorities)

    /** The CONNECTED of socket [sessionId], with the attributes its handshake left, as Spring publishes it. */
    private fun connected(
        sessionId: String,
        user: Principal?,
        handshake: Map<String, Any>,
    ) {
        val accessor = StompHeaderAccessor.create(StompCommand.CONNECTED).apply { this.sessionId = sessionId }

        SimpAttributesContextHolder.setAttributes(SimpAttributes(sessionId, handshake.toMutableMap()))

        try {
            listener.handleWebSocketConnectListener(
                SessionConnectedEvent(this, MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders), user),
            )
        } finally {
            SimpAttributesContextHolder.resetAttributes()
        }
    }

    @Test
    fun `a live token's socket is held with the auth session its token named, and left open`() {
        connected("s1", user, mapOf(WebSocketHandshakeHandler.AUTH_SESSION_ATTRIBUTE to "A"))

        verify(sessionPresence).connected("s1", principal, "A")
        assertThat(sent).isEmpty()
    }

    @Test
    fun `a socket whose token was revoked before its handshake is held as a guest's, then told so and closed`() {
        connected(
            "s1",
            null,
            mapOf(
                WebSocketHandshakeHandler.AUTH_SESSION_ATTRIBUTE to "A",
                WebSocketHandshakeHandler.AUTH_SESSION_REVOKED_ATTRIBUTE to true,
            ),
        )

        verify(sessionPresence).connected("s1", null, "A")
        assertThat(sent).singleElement().satisfies({ message ->
            val frame = StompHeaderAccessor.wrap(message)

            assertThat(frame.command).isEqualTo(StompCommand.ERROR)
            assertThat(frame.sessionId).isEqualTo("s1")
            assertThat(frame.message).startsWith(RevokedSockets.SESSION_REVOKED)
        })
    }

    @Test
    fun `a socket opened without a token is held with no auth session, and left open`() {
        connected("s1", null, emptyMap())

        verify(sessionPresence).connected("s1", null, null)
        assertThat(sent).isEmpty()
    }
}
