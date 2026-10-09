package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.presence.UserActivityInterceptor
import com.playchess2earn.chess.shared.maintenance.MaintenanceChannelInterceptor
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
import org.springframework.messaging.simp.config.ChannelRegistration
import org.springframework.messaging.simp.config.MessageBrokerRegistry
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker
import org.springframework.web.socket.config.annotation.StompEndpointRegistry
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer


@Configuration
@EnableWebSocketMessageBroker
class WebSocketConfig(
    private val corsProps: CorsProperties,
    private val webSocketHandshakeHandler: WebSocketHandshakeHandler,
    private val relayProps: StompRelayProperties,
    private val maintenanceChannelInterceptor: MaintenanceChannelInterceptor,
    private val userActivityInterceptor: UserActivityInterceptor,
) : WebSocketMessageBrokerConfigurer {
    private val log = LoggerFactory.getLogger(WebSocketConfig::class.java)

    override fun configureMessageBroker(config: MessageBrokerRegistry) {
        // Fan-out goes through `/topic` in both modes. User-targeted channels are
        // plain topics too (`/topic/user/{userId}/...`, see AfterCommitListener),
        // so we deliberately do NOT register Spring's `/user` destination prefix —
        // nothing relies on the user-registry, which keeps relay mode trivial.
        if (relayProps.enabled) {
            log.info(
                "STOMP: external broker relay enabled -> {}:{}, client login {}, system login {}",
                relayProps.host,
                relayProps.port,
                relayProps.clientLogin,
                relayProps.user,
            )

            if (relayProps.clientLogin == relayProps.user) {
                log.warn(
                    "STOMP: client sessions share the system login on the broker, which may publish to every " +
                        "topic; set STOMP_RELAY_CLIENT_USER and STOMP_RELAY_CLIENT_PASS (EG-534)",
                )
            }

            config.enableStompBrokerRelay("/topic")
                .setRelayHost(relayProps.host)
                .setRelayPort(relayProps.port)
                .setClientLogin(relayProps.clientLogin)
                .setClientPasscode(relayProps.clientPasscode)
                .setSystemLogin(relayProps.user)
                .setSystemPasscode(relayProps.pass)
                .setSystemHeartbeatSendInterval(15000)
                .setSystemHeartbeatReceiveInterval(15000)
        } else {
            log.info("STOMP: in-memory SimpleBroker enabled (single-node only)")

            config.enableSimpleBroker("/topic")
                .setTaskScheduler(heartBeatScheduler())
                .setHeartbeatValue(longArrayOf(15000, 15000))
        }

        config.setApplicationDestinationPrefixes("/app")
    }

    override fun registerStompEndpoints(registry: StompEndpointRegistry) {
        registry
            .addEndpoint("/ws")
            .setAllowedOrigins(*corsProps.subdomains.toTypedArray<String>())
            .setHandshakeHandler(webSocketHandshakeHandler)
            .withSockJS()
    }

    /**
     * A revoked session's CONNECT refused first (EG-537), then the maintenance
     * wall and the activity stamp, on the realtime side.
     *
     * Without the first, a player already in a game is the last to know the
     * platform is down — the HTTP interceptor never sees their socket. The second
     * is the only place that can tell an account still doing things from a tab
     * left open, which is what the catalog's idle status is made of.
     */
    override fun configureClientInboundChannel(registration: ChannelRegistration) {
        registration.interceptors(RevokedSessionInterceptor, maintenanceChannelInterceptor, userActivityInterceptor)
    }

    /**
     * The SimpleBroker's heart-beats, on a daemon thread of their own. Not a
     * bean on purpose (EG-520): a second `TaskScheduler` bean beside the
     * broker's own left Spring no default for `@Scheduled`, and it ran every
     * job of the replica on one fallback thread.
     */
    private fun heartBeatScheduler(): TaskScheduler =
        ThreadPoolTaskScheduler().apply {
            setThreadNamePrefix("stomp-heartbeat-")
            isDaemon = true
            initialize()
        }
}