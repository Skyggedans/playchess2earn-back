package com.playchess2earn.chess.livekit

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration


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
    /** How long one LiveKit API attempt may take to connect. */
    val connectTimeout: Duration = Duration.ofSeconds(2),
    /** How long one attempt may wait on LiveKit for each read and write once connected. */
    val readTimeout: Duration = Duration.ofSeconds(5),
    /**
     * How long a round's recording is kept after it ends, or after its row was
     * written when it never ended, unless a case about the game still holds it
     * (EG-639). See `RecordingRetentionService`.
     */
    val recordingRetention: Duration = Duration.ofDays(30),
)
