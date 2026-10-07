package com.playchess2earn.chess.shared.web

import org.springframework.boot.context.properties.ConfigurationProperties


/**
 * STOMP broker configuration. With [enabled] = false (the default) the app uses
 * Spring's in-memory `SimpleBroker` — single-node only. Flip [enabled] = true to
 * route message fan-out through an external STOMP relay (ActiveMQ Artemis), which
 * makes delivery node-agnostic and unlocks horizontal scaling behind a balancer.
 *
 * Port 61616 is Artemis' multi-protocol acceptor, the one configured with
 * `multicastPrefix=/topic/` — required for our slash-delimited topic destinations
 * to route as pub/sub. (RabbitMQ's STOMP adapter can't handle "/" in topic names.)
 *
 * Two broker logins (EG-534): [user]/[pass] for the relay's own system session,
 * which publishes, and [clientUser]/[clientPass] for the session the relay opens
 * per client socket, which only subscribes. Artemis grants the client login no
 * `send` (artemis/broker-*.xml), so a client frame the STOMP rules let through
 * by mistake still cannot fan out like a server frame. A blank [clientUser]
 * falls back to the system login: a dev broker has only that one.
 */
@ConfigurationProperties(prefix = "app.stomp-relay")
data class StompRelayProperties(
    val enabled: Boolean = false,
    val host: String = "localhost",
    val port: Int = 61616,
    val user: String = "guest",
    val pass: String = "guest",
    val clientUser: String = "",
    val clientPass: String = "",
) {
    val clientLogin: String get() = clientUser.ifBlank { user }

    val clientPasscode: String get() = if (clientUser.isBlank()) pass else clientPass
}
