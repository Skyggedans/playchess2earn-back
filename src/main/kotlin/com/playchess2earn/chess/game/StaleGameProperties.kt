package com.playchess2earn.chess.game

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "game.stale")
data class StaleGameProperties(
    /** Idle age (by updatedAt) before an in-progress game is abandoned. */
    val abandonAfter: Duration = Duration.ofHours(24),
    /** How often the scheduled cleanup runs. */
    val checkRate: Duration = Duration.ofHours(1),
    /** Master switch for the scheduled cleanup job. */
    val enabled: Boolean = true,
)
