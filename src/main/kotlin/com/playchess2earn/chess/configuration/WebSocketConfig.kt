package com.playchess2earn.chess.configuration

import com.playchess2earn.chess.props.CorsProperties
import com.playchess2earn.chess.security.WebsocketHandshakeHandler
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
    private val websocketHandshakeHandler: WebsocketHandshakeHandler
) : WebSocketMessageBrokerConfigurer {
    override fun configureMessageBroker(config: MessageBrokerRegistry) {
        with(config) {
            enableSimpleBroker("/topic", "/user")
                .setTaskScheduler(heartBeatScheduler())
                .setHeartbeatValue(longArrayOf(15000, 15000))
            setApplicationDestinationPrefixes("/app")
            setUserDestinationPrefix("/user")
        }
    }

    override fun registerStompEndpoints(registry: StompEndpointRegistry) {
        registry
            .addEndpoint("/ws")
            .setAllowedOrigins(*corsProps.subdomains.toTypedArray<String>())
            .setHandshakeHandler(websocketHandshakeHandler)
            .withSockJS()
    }

    @Bean
    fun heartBeatScheduler(): TaskScheduler = ThreadPoolTaskScheduler()
}