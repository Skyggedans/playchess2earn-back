package com.playchess2earn.chess.trophy

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration


/**
 * How long a user's computed trophy progress stays fresh before the next read
 * recomputes it.
 *
 * This TTL is the whole scheduler: a finished game marks rows stale explicitly,
 * but Clean Hands grows with no event at all, so the read path needs a timer
 * regardless. Six hours keeps a *day* counter at most six hours behind — which
 * is invisible — while a cold profile view costs one recompute rather than one
 * per page view.
 */
@ConfigurationProperties(prefix = "trophy")
data class TrophyProperties(
    val ttl: Duration = Duration.ofHours(6),
)
