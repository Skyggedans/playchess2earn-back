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
)
