package com.playchess2earn.chess.shared.web

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ExecutorSubscribableChannel
import org.springframework.messaging.support.MessageBuilder
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.messaging.StompSubProtocolHandler
import org.springframework.web.socket.messaging.SubProtocolWebSocketHandler

/**
 * A socket whose token's auth session was revoked before its handshake
 * (EG-537): its CONNECT is refused with SESSION_REVOKED.
 *
 * Refused at the CONNECT, on the thread that reads it, and not answered after
 * CONNECTED: an ERROR sent to the client channel while the CONNECTED frame is
 * still being written waits in the session's buffer, and the close that
 * follows the ERROR drops it. The client then saw a socket close for no
 * reason, and reconnected with the same token every few seconds.
 */
class RevokedSessionInterceptorTest {
    private val channel = mock(MessageChannel::class.java)

    private fun frame(
        command: StompCommand,
        handshake: Map<String, Any>,
    ) = StompHeaderAccessor.create(command).run {
        sessionId = "s1"
        sessionAttributes = handshake.toMutableMap()
        MessageBuilder.createMessage(ByteArray(0), messageHeaders)
    }

    private val revoked =
        mapOf(
            WebSocketHandshakeHandler.AUTH_SESSION_ATTRIBUTE to "A",
            WebSocketHandshakeHandler.AUTH_SESSION_REVOKED_ATTRIBUTE to true,
        )

    @Test
    fun `a CONNECT whose token was revoked at the handshake is refused with SESSION_REVOKED`() {
        assertThatThrownBy { RevokedSessionInterceptor.preSend(frame(StompCommand.CONNECT, revoked), channel) }
            .isInstanceOf(MessageDeliveryException::class.java)
            .hasMessageStartingWith(RevokedSockets.SESSION_REVOKED)
    }

    @Test
    fun `a live token's CONNECT, and a guest's, go through`() {
        val live = frame(StompCommand.CONNECT, mapOf(WebSocketHandshakeHandler.AUTH_SESSION_ATTRIBUTE to "A"))
        val guest = frame(StompCommand.CONNECT, emptyMap())

        assertThat(RevokedSessionInterceptor.preSend(live, channel)).isSameAs(live)
        assertThat(RevokedSessionInterceptor.preSend(guest, channel)).isSameAs(guest)
    }

    @Test
    fun `the refusal reaches the socket as an ERROR, with no CONNECTED before it, and Spring closes it`() {
        // The whole inbound path, through Spring's own handlers, as a revoked
        // token's CONNECT arrives over the wire.
        val inbound = ExecutorSubscribableChannel().apply { addInterceptor(RevokedSessionInterceptor) }
        val handler =
            SubProtocolWebSocketHandler(inbound, ExecutorSubscribableChannel()).apply {
                addProtocolHandler(StompSubProtocolHandler())
                start()
            }
        val socket = mock(WebSocketSession::class.java)

        given(socket.id).willReturn("s1")
        given(socket.isOpen).willReturn(true)
        given(socket.attributes).willReturn(revoked.toMutableMap())
        handler.afterConnectionEstablished(socket)

        handler.handleMessage(socket, TextMessage("CONNECT\naccept-version:1.2\nhost:/\nheart-beat:0,0\n\n\u0000"))

        val frames = ArgumentCaptor.forClass(WebSocketMessage::class.java)

        verify(socket, atLeastOnce()).sendMessage(frames.capture())
        assertThat(frames.allValues.map { (it as TextMessage).payload.substringBefore('\n') }).containsExactly("ERROR")
        assertThat((frames.value as TextMessage).payload).contains("message:${RevokedSockets.SESSION_REVOKED}")
        verify(socket).close(CloseStatus.PROTOCOL_ERROR)
    }
}
