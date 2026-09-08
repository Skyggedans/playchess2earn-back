package com.playchess2earn.chess.presence

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * How long a connected-but-quiet session stays "online" before it reads as idle.
 *
 * Idle is the absence of activity, so nothing raises an event for it: the value
 * is a threshold a sweep compares against, not a timer. Five minutes is the
 * common "away" convention and short enough to be visible while someone watches
 * the board.
 */
@ConfigurationProperties(prefix = "presence")
data class PresenceProperties(
    val idleAfter: Duration = Duration.ofMinutes(5),
)
