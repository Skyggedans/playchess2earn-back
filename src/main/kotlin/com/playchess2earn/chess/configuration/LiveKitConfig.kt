package com.playchess2earn.chess.configuration

import com.playchess2earn.chess.props.LiveKitProperties
import io.livekit.server.RoomServiceClient
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class LiveKitConfig(
    private val liveKitProps: LiveKitProperties
) {
    @Bean
    fun roomServiceClient(): RoomServiceClient = RoomServiceClient.createClient(
        liveKitProps.url,
        liveKitProps.key,
        liveKitProps.secret
    )
}