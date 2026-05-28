package com.playchess2earn.chess.livekit

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties(prefix = "livekit")
data class LiveKitProperties(
    val url: String?,
    val key: String?,
    val secret: String?,
    /** Delete the room after this many seconds of no participants. */
    val emptyTimeoutSeconds: Int = 60,
    /** Hard cap on participants per room (2 players + spectators). 0 = LiveKit default. */
    val maxParticipants: Int = 0,
    /** Retries for transient LiveKit API failures. */
    val maxRetries: Int = 2,
)