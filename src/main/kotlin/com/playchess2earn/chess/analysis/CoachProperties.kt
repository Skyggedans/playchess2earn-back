package com.playchess2earn.chess.analysis

import org.springframework.boot.context.properties.ConfigurationProperties

/** The post-game coach's allowance (EG-794). */
@ConfigurationProperties(prefix = "coach")
data class CoachProperties(
    /**
     * Questions a player may ask for free per UTC calendar day, across every
     * game. The recap is not one of them. The paid tier is not designed yet, so
     * past this the coach refuses with `COACH_QUOTA_EXCEEDED`.
     */
    val freeQuestionsPerDay: Int = 2,
    /** How long a streamed answer may run before the stream is closed. */
    val streamTimeoutMs: Long = 180_000,
)
