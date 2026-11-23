package com.playchess2earn.chess.analysis

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * The post-game coach's stream (EG-794). Its questions are paid since EG-807
 * — see [AnalysisCreditProperties] — and the free daily allowance is gone.
 */
@ConfigurationProperties(prefix = "coach")
data class CoachProperties(
    /** How long a streamed answer may run before the stream is closed. */
    val streamTimeoutMs: Long = 180_000,
)
