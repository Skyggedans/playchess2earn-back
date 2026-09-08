package com.playchess2earn.chess.presence

import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.MessageBuilder
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken

/**
 * Which STOMP frames count as a person doing something.
 *
 * This is the test that keeps IDLE reachable. Heartbeats are what a *connection*
 * does, not what a *person* does: count them and every open tab is permanently
 * active, the idle branch becomes dead code, and nothing else in the suite would
 * ever notice.
 */
class UserActivityInterceptorTest {
    private val presenceService = mock(OnlinePresenceService::class.java)
    private val interceptor = UserActivityInterceptor(presenceService)
    private val channel = mock(MessageChannel::class.java)

    @Test
    fun `a send is activity`() {
        interceptor.preSend(frame(StompCommand.SEND, authenticated()), channel)

        verify(presenceService).markActive(7L)
    }

    @Test
    fun `a subscribe is activity`() {
        interceptor.preSend(frame(StompCommand.SUBSCRIBE, authenticated()), channel)

        verify(presenceService).markActive(7L)
    }

    @Test
    fun `a heartbeat is not`() {
        // A frame with no command at all is what a heartbeat looks like here.
        interceptor.preSend(frame(null, authenticated()), channel)

        verify(presenceService, never()).markActive(anyLong())
    }

    @Test
    fun `a connect is not, because markOnline already stamped it`() {
        interceptor.preSend(frame(StompCommand.CONNECT, authenticated()), channel)

        verify(presenceService, never()).markActive(anyLong())
    }

    @Test
    fun `an anonymous frame stamps nobody`() {
        interceptor.preSend(frame(StompCommand.SEND, null), channel)

        verify(presenceService, never()).markActive(anyLong())
    }

    @Test
    fun `the message travels on untouched`() {
        val message = frame(StompCommand.SEND, authenticated())

        assert(interceptor.preSend(message, channel) === message)
    }

    private fun frame(command: StompCommand?, user: UsernamePasswordAuthenticationToken?): Message<*> {
        val accessor = StompHeaderAccessor.create(command ?: StompCommand.STOMP)

        if (command == null) {
            // StompHeaderAccessor.create needs a command; strip it back off so
            // the accessor reads the way a heartbeat does.
            accessor.setHeader("stompCommand", null)
        }

        accessor.user = user

        return MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)
    }

    private fun authenticated(): UsernamePasswordAuthenticationToken {
        val principal =
            UserPrincipal(
                User(
                    id = 7,
                    email = "zugzwang_zoe@example.com",
                    nickname = "zugzwang_zoe",
                    roles = listOf(UserRole.USER),
                    enabled = true,
                ),
            )

        return UsernamePasswordAuthenticationToken(principal, null, principal.authorities)
    }
}
