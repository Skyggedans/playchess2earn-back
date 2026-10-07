package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.presence.UserActivityInterceptor
import com.playchess2earn.chess.shared.maintenance.MaintenanceChannelInterceptor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.messaging.simp.config.ChannelRegistration
import org.springframework.messaging.simp.config.MessageBrokerRegistry
import org.springframework.messaging.simp.stomp.StompBrokerRelayMessageHandler
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.messaging.support.ExecutorSubscribableChannel

/**
 * Which broker login each relay session uses (EG-534).
 *
 * The relay opens one broker session per client socket plus one system
 * session of its own. Artemis can only tell them apart, and refuse a
 * client what only the server may do (publish, manage), if they log in as
 * different users. With one login for both, any gap in the application's
 * STOMP rules was a gap on the broker as well.
 */
class WebSocketConfigTest {
    @Test
    fun `client sessions log in with the client login, the system session with the system login`() {
        val relay =
            relayFor(
                StompRelayProperties(enabled = true, user = "sys", pass = "sys-pw", clientUser = "pc2e-client", clientPass = "client-pw"),
            )

        assertThat(relay.clientLogin).isEqualTo("pc2e-client")
        assertThat(relay.clientPasscode).isEqualTo("client-pw")
        assertThat(relay.systemLogin).isEqualTo("sys")
        assertThat(relay.systemPasscode).isEqualTo("sys-pw")
    }

    @Test
    fun `with no client login configured, client sessions use the system login, as a dev broker has only that one`() {
        val relay = relayFor(StompRelayProperties(enabled = true, user = "guest", pass = "guest"))

        assertThat(relay.clientLogin).isEqualTo("guest")
        assertThat(relay.clientPasscode).isEqualTo("guest")
    }

    @Test
    fun `a revoked session's CONNECT is refused before anything else on the inbound channel sees it`() {
        // EG-537: the refusal must come from the inbound channel, before the
        // CONNECT reaches the broker, so that no CONNECTED races its ERROR.
        val registration = Inbound()

        config(StompRelayProperties()).configureClientInboundChannel(registration)

        assertThat(registration.all().first()).isSameAs(RevokedSessionInterceptor)
    }

    private fun config(props: StompRelayProperties) =
        WebSocketConfig(
            CorsProperties(emptyList()),
            mock(WebSocketHandshakeHandler::class.java),
            props,
            mock(MaintenanceChannelInterceptor::class.java),
            mock(UserActivityInterceptor::class.java),
        )

    private fun relayFor(props: StompRelayProperties): StompBrokerRelayMessageHandler {
        val registry = Registry()

        config(props).configureMessageBroker(registry)

        return registry.relay()
    }

    /** The inbound channel's registration as the broker configuration reads it back. */
    private class Inbound : ChannelRegistration() {
        fun all(): List<ChannelInterceptor> = interceptors
    }

    /** The registry as the broker configuration reads it back. */
    private class Registry : MessageBrokerRegistry(ExecutorSubscribableChannel(), ExecutorSubscribableChannel()) {
        fun relay(): StompBrokerRelayMessageHandler = getStompBrokerRelay(ExecutorSubscribableChannel())!!
    }
}
