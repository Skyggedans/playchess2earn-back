package com.playchess2earn.chess.lobby

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * When a board nobody came to stops waiting (EG-721).
 *
 * An open board used to wait for ever: the stake stayed frozen and the row
 * stayed in the lobby until its creator pressed Cancel, which somebody who
 * closed the tab never does.
 */
@ConfigurationProperties(prefix = "lobby.stale")
data class LobbyStaleProperties(
    /**
     * How long a board may wait for an opponent before it is cancelled.
     *
     * Thirty days, not one: with few players online a board is meant to wait
     * until somebody comes (moykin, 2026-11-11), so this is only the end of a
     * board its creator has plainly abandoned — the stand's were five months
     * old. A creator who has merely stepped away keeps their place.
     */
    val expireAfter: Duration = Duration.ofDays(30),
    /** How often the sweep runs. */
    val checkRate: Duration = Duration.ofMinutes(15),
    /** Master switch for the sweep. */
    val enabled: Boolean = true,
)
