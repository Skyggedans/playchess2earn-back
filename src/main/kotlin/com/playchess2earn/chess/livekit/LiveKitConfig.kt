package com.playchess2earn.chess.livekit

import io.livekit.server.EgressServiceClient
import io.livekit.server.RoomServiceClient
import io.livekit.server.WebhookReceiver
import io.livekit.server.okhttp.OkHttpFactory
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
        boundedHttp(),
    )

    @Bean
    fun egressServiceClient(): EgressServiceClient = EgressServiceClient.createClient(
        liveKitProps.url!!,
        liveKitProps.key!!,
        liveKitProps.secret!!,
        boundedHttp(),
    )

    /**
     * The HTTP client both API clients call LiveKit with, every attempt bounded
     * by [LiveKitProperties.connectTimeout] and [LiveKitProperties.readTimeout]
     * (EG-524). The SDK's own is OkHttp's defaults, ten seconds to connect and
     * ten per read, and with three attempts a LiveKit that took the connection
     * and never answered held the calling thread for half a minute.
     */
    private fun boundedHttp() =
        OkHttpFactory(okHttpConfigurator = { http ->
            val _ =
                http
                    .connectTimeout(liveKitProps.connectTimeout)
                    .readTimeout(liveKitProps.readTimeout)
                    .writeTimeout(liveKitProps.readTimeout)
        })

    @Bean
    fun webhookReceiver(): WebhookReceiver = WebhookReceiver(
        liveKitProps.key!!,
        liveKitProps.secret!!,
    )
}