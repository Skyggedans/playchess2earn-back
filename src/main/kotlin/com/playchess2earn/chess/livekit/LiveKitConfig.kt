package com.playchess2earn.chess.livekit

import io.livekit.server.EgressServiceClient
import io.livekit.server.RoomServiceClient
import io.livekit.server.WebhookReceiver
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration


@Configuration
class LiveKitConfig(
    private val liveKitProps: LiveKitProperties
) {
    @Bean
    fun roomServiceClient(): RoomServiceClient = RoomServiceClient.createClient(
        liveKitProps.url!!,
        liveKitProps.key!!,
        liveKitProps.secret!!,
    )

    @Bean
    fun egressServiceClient(): EgressServiceClient = EgressServiceClient.createClient(
        liveKitProps.url!!,
        liveKitProps.key!!,
        liveKitProps.secret!!,
    )

    @Bean
    fun webhookReceiver(): WebhookReceiver = WebhookReceiver(
        liveKitProps.key!!,
        liveKitProps.secret!!,
    )
}