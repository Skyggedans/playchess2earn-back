package com.playchess2earn.chess.shared.web

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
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
) : WebSocketMessageBrokerConfigurer {
    private val log = LoggerFactory.getLogger(WebSocketConfig::class.java)

    override fun configureMessageBroker(config: MessageBrokerRegistry) {
        // Fan-out goes through `/topic` in both modes. User-targeted channels are
        // plain topics too (`/topic/user/{userId}/...`, see AfterCommitListener),
        // so we deliberately do NOT register Spring's `/user` destination prefix —
        // nothing relies on the user-registry, which keeps relay mode trivial.
        if (relayProps.enabled) {
            log.info("STOMP: external broker relay enabled -> {}:{}", relayProps.host, relayProps.port)

            config.enableStompBrokerRelay("/topic")
                .setRelayHost(relayProps.host)
                .setRelayPort(relayProps.port)
                .setClientLogin(relayProps.user)
                .setClientPasscode(relayProps.pass)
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

    @Bean
    fun heartBeatScheduler(): TaskScheduler = ThreadPoolTaskScheduler()
}