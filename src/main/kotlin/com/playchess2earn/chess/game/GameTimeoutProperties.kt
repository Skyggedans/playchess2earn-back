package com.playchess2earn.chess.game

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Where a loss on the clock stops looking like chess.
 *
 * A player who runs out of time with seconds left was playing. One who had
 * a minute or more, a live session, and made no move at all was not — their
 * client froze, the way 9je9uqI5's did with ~154 s on the clock. The line
 * between the two is [frozenClock]; [GameTimeoutMetrics] counts each side of
 * it under its own name.
 */
@ConfigurationProperties(prefix = "game.timeout")
data class GameTimeoutProperties(
    /** With this much clock or more left, a timeout is a silent client, not time trouble. */
    val frozenClock: Duration = Duration.ofSeconds(60),
)
