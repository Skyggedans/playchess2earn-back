package com.playchess2earn.chess.analysis

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties(prefix = "analysis")
data class AnalysisProperties(
    val enabled: Boolean = true,
    val engineUrl: String? = null,
    val moveTimeMs: Int = 150,
    val requestTimeoutMs: Int = 1500,
    /** Per-position think time for the deeper post-game pass. */
    val gameMoveTimeMs: Int = 300,
    /** Read timeout for the whole-game analysis call (covers every position). */
    val gameRequestTimeoutMs: Int = 180_000,
)
