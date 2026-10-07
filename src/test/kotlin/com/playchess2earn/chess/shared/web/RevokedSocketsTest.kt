package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ExecutorSubscribableChannel
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.messaging.StompSubProtocolHandler
import org.springframework.web.socket.messaging.SubProtocolWebSocketHandler
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * A revoked auth session loses the sockets it already had open (EG-537).
 *
 * The handshake checks the denylist only when a socket opens (EG-535), so a
 * socket opened before the revoke kept its user: the user's own topics, and
 * commands sent in their name, for as long as the socket lived. Every socket
 * now carries the auth session its token named, and a socket of a revoked
 * one is told so with a STOMP ERROR, after which Spring closes it.
 *
 * The denylist is a live Redis: the sweep asks it about every socket of its
 * replica on every pass, in one request.
 */
class RevokedSocketsTest : RedisTest() {
    private val props = JwtProperties(secretKey = "test-secret", accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168)

    private val roundTrips = AtomicInteger()

    private val denylist = TokenDenylistService(countingTemplate(roundTrips), props)

    private val sessions = StompSessions()

    private val sent = mutableListOf<Message<*>>()

    private val outbound =
        object : MessageChannel {
            override fun send(
                message: Message<*>,
                timeout: Long,
            ): Boolean = sent.add(message)
        }

    private val sockets = RevokedSockets(sessions, denylist, outbound)

    private fun principal(id: Long) =
        UserPrincipal(User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER)))

    /** The sockets told their session is revoked: each got an ERROR frame naming it. */
    private fun told(): List<String> =
        sent.map { message ->
            val frame = StompHeaderAccessor.wrap(message)

            assertThat(frame.command).isEqualTo(StompCommand.ERROR)
            assertThat(frame.message).startsWith(RevokedSockets.SESSION_REVOKED)

            frame.sessionId!!
        }

    /**
     * Seven sockets on this replica: user 7 on two devices (auth sessions A
     * and B) and with a token from before sessions; user 8 on device C; two
     * guests, one of them a socket whose token was already revoked at its
     * handshake.
     */
    private fun openSockets() {
        sessions.open("7-on-A", principal(7L), "A")
        sessions.open("7-on-B", principal(7L), "B")
        sessions.open("7-sessionless", principal(7L), null)
        sessions.open("8-on-C", principal(8L), "C")
        sessions.open("guest", null, null)
        sessions.open("guest-on-revoked-A", null, "A")
    }

    @Test
    fun `a pass closes every socket of a revoked session, and no other`() {
        openSockets()
        denylist.revoke("A")

        sockets.closeRevoked()

        assertThat(told()).containsExactlyInAnyOrder("7-on-A", "guest-on-revoked-A")
    }

    @Test
    fun `with no session revoked, a pass closes nothing`() {
        openSockets()

        sockets.closeRevoked()

        assertThat(sent).isEmpty()
    }

    @Test
    fun `a pass asks the denylist once, however many sockets it holds`() {
        openSockets()
        (1..20).forEach { sessions.open("more-$it", principal(100L + it), "S$it") }
        denylist.revoke("C")
        roundTrips.set(0)

        sockets.closeRevoked()

        assertThat(roundTrips.get()).isEqualTo(1)
        assertThat(told()).containsExactly("8-on-C")
    }

    @Test
    fun `a pass over sockets that name no auth session does not ask the denylist`() {
        sessions.open("7-sessionless", principal(7L), null)
        sessions.open("guest", null, null)

        sockets.closeRevoked()

        assertThat(roundTrips.get()).isZero()
        assertThat(sent).isEmpty()
    }

    @Test
    fun `a socket already closed is not told again`() {
        openSockets()
        denylist.revoke("B")
        sessions.close("7-on-B", Instant.EPOCH)

        sockets.closeRevoked()

        assertThat(sent).isEmpty()
    }

    @Test
    fun `the sockets of named auth sessions close at once, without asking the denylist`() {
        openSockets()
        roundTrips.set(0)

        sockets.closeAuthSessions(listOf("A", "C"))

        assertThat(told()).containsExactlyInAnyOrder("7-on-A", "guest-on-revoked-A", "8-on-C")
        assertThat(roundTrips.get()).isZero()
    }

    @Test
    fun `a user's sockets close, except the kept session's`() {
        openSockets()

        sockets.closeUser(7L, keep = "B")

        assertThat(told()).containsExactlyInAnyOrder("7-on-A", "7-sessionless")
    }

    @Test
    fun `with no session kept, every socket of the user closes`() {
        openSockets()

        sockets.closeUser(7L)

        assertThat(told()).containsExactlyInAnyOrder("7-on-A", "7-on-B", "7-sessionless")
    }

    @Test
    fun `the ERROR frame reaches the socket, and Spring closes it`() {
        // The whole path, through Spring's own handlers: the frame carries the
        // reason the client acts on, and STOMP 1.2 closes the socket after an
        // ERROR. Nothing here holds a socket by id but Spring.
        val channel = ExecutorSubscribableChannel()
        val handler =
            SubProtocolWebSocketHandler(ExecutorSubscribableChannel(), channel).apply {
                addProtocolHandler(StompSubProtocolHandler())
                start()
            }
        val socket = mock(WebSocketSession::class.java)

        given(socket.id).willReturn("7-on-A")
        given(socket.isOpen).willReturn(true)
        given(socket.attributes).willReturn(mutableMapOf())
        handler.afterConnectionEstablished(socket)

        RevokedSockets(sessions, denylist, channel).close("7-on-A")

        val frame = ArgumentCaptor.forClass(WebSocketMessage::class.java)

        verify(socket, atLeastOnce()).sendMessage(frame.capture())
        assertThat((frame.value as TextMessage).payload)
            .startsWith("ERROR\n")
            .contains("message:${RevokedSockets.SESSION_REVOKED}")
        verify(socket).close(CloseStatus.PROTOCOL_ERROR)
    }
}
