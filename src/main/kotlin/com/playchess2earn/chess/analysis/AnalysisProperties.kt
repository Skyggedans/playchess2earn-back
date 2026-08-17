package com.playchess2earn.chess.analysis

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "analysis")
data class AnalysisProperties(
    val enabled: Boolean = true,
    val engineUrl: String? = null,
    val moveTimeMs: Int = 150,
    val requestTimeoutMs: Int = 1500,
    /**
     * Per-position think time for the deeper post-game pass.
     *
     * One value for every whole-game analysis, on-demand and automatic alike:
     * results measured at different engine strengths are not comparable, and
     * fair-play scoring reads the same rows the analysis screen does. Changing
     * this invalidates comparisons against everything analysed before it — which
     * is why each row records the `move_time_ms` it was actually produced with.
     */
    val gameMoveTimeMs: Int = 300,
    /** Read timeout for the whole-game analysis call (covers every position). */
    val gameRequestTimeoutMs: Int = 180_000,
)
