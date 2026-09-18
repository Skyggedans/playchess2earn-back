package com.playchess2earn.chess.shared.maintenance

import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mockito.mock
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.MessageBuilder
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken


class MaintenanceChannelInterceptorTest {
    private val channel = mock(MessageChannel::class.java)
    private val state = mock(MaintenanceStatePort::class.java)

    private fun interceptor(enabled: Boolean = true) =
        MaintenanceChannelInterceptor(
            MaintenancePolicy(MaintenanceProperties(enabled = enabled), state),
        )

    private fun frame(
        command: StompCommand,
        vararg roles: UserRole,
    ): Message<*> {
        val accessor = StompHeaderAccessor.create(command)

        if (roles.isNotEmpty()) {
            // The session's principal is the authentication token the handshake
            // set, the same shape UserActivityInterceptor unwraps.
            val principal = UserPrincipal(User(id = 1L, email = "c@pc2e.local", nickname = "canary", roles = roles.toList()))

            accessor.user = UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
        }

        return MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)
    }

    /** The deploy canary plays behind the wall; a signed-in player does not. */
    @ParameterizedTest
    @EnumSource(value = StompCommand::class, names = ["CONNECT", "SEND"])
    fun `a service account acts behind the wall`(command: StompCommand) {
        assertThat(interceptor().preSend(frame(command, UserRole.USER, UserRole.SERVICE), channel)).isNotNull()
    }

    @Test
    fun `a signed-in player does not act behind the wall`() {
        assertThatThrownBy { interceptor().preSend(frame(StompCommand.SEND, UserRole.USER), channel) }
            .isInstanceOf(MessageDeliveryException::class.java)
    }

    @Test
    fun `switched off, a socket connects as usual`() {
        assertThat(interceptor(enabled = false).preSend(frame(StompCommand.CONNECT), channel))
            .isNotNull()
    }

    @Test
    fun `a new socket is refused while the platform is down`() {
        assertThatThrownBy { interceptor().preSend(frame(StompCommand.CONNECT), channel) }
            .isInstanceOf(MessageDeliveryException::class.java)
            .hasMessageContaining("MAINTENANCE")
    }

    /**
     * The point of the whole interceptor: a player already sitting in a game
     * would otherwise keep making moves into a platform that is not there.
     */
    @Test
    fun `an already-connected client may not act`() {
        assertThatThrownBy { interceptor().preSend(frame(StompCommand.SEND), channel) }
            .isInstanceOf(MessageDeliveryException::class.java)
    }

    /**
     * Receiving still works, so whatever was in flight can land. "Down" means
     * you cannot act, not that the screen goes blank mid-frame.
     */
    @ParameterizedTest
    @EnumSource(
        value = StompCommand::class,
        names = ["SUBSCRIBE", "UNSUBSCRIBE", "DISCONNECT", "ACK"],
    )
    fun `listening and leaving are still allowed`(command: StompCommand) {
        assertThat(interceptor().preSend(frame(command), channel)).isNotNull()
    }
}
