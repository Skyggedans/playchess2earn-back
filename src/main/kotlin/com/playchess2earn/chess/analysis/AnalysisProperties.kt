package com.playchess2earn.chess.analysis

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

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
    /** Re-queuing the rounds nobody is analysing any more (EG-529). */
    val recovery: Recovery = Recovery(),
) {
    data class Recovery(
        /** How often one replica, under a cluster-wide lock, looks for them. */
        val rate: Duration = Duration.ofMinutes(1),
        /**
         * Rounds handed to the pool per pass, at most, and never more than it has
         * room for: the queue is shared with the rounds players are waiting on.
         */
        val batch: Int = 20,
        /**
         * How long past the engine call's own read timeout a RUNNING claim is
         * still trusted. An older one's replica stopped or hung, and the round
         * goes back to PENDING.
         */
        val claimGrace: Duration = Duration.ofMinutes(1),
    )
}
