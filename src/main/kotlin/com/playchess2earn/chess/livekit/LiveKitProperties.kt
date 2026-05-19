package com.playchess2earn.chess.livekit

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties(prefix = "livekit")
data class LiveKitProperties(
    val url: String?,
    val key: String?,
    val secret: String?,
)