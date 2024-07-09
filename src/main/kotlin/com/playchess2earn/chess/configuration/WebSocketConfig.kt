package com.playchess2earn.chess.configuration

import com.playchess2earn.chess.security.WebsocketHandshakeHandler
import org.springframework.beans.factory.annotation.Value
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
    @Value("\${cors.subdomains}") private val subdomains: List<String>,
    private val websocketHandshakeHandler: WebsocketHandshakeHandler,
) : WebSocketMessageBrokerConfigurer {
    override fun configureMessageBroker(config: MessageBrokerRegistry) {
        with(config) {
            enableSimpleBroker("/topic")
                .setTaskScheduler(heartBeatScheduler())
                .setHeartbeatValue(longArrayOf(15000, 15000))
            setApplicationDestinationPrefixes("/app")
            setUserDestinationPrefix("/user")
        }
    }

    override fun registerStompEndpoints(registry: StompEndpointRegistry) {
        registry
            .addEndpoint("/ws")
            .setAllowedOrigins(*subdomains.toTypedArray<String>())
            .setHandshakeHandler(websocketHandshakeHandler)
            .withSockJS()
    }

    @Bean
    fun heartBeatScheduler(): TaskScheduler = ThreadPoolTaskScheduler()
}