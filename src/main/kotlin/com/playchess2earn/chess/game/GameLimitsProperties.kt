package com.playchess2earn.chess.game

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Ceilings on how far one board can be taken.
 *
 * `rematch` has never had a limit: confirming a rematch increments
 * `currentRoundNumber` on the same lobby row, forever. That matters beyond
 * fair play — every consumer that counts games by counting `games` rows is
 * undercounting by however many rematches happened, and the per-pair challenge
 * cap in `lobby` counts challenges rather than boards for the same reason.
 */
@ConfigurationProperties(prefix = "game.limits")
data class GameLimitsProperties(
    val enabled: Boolean = true,
    /**
     * Rounds a single staked board may be replayed to.
     *
     * Generous for a long session between two people enjoying themselves, and a
     * real ceiling on using one lobby row as an unmetered money channel. Casual
     * games are not capped.
     */
    val maxStakedRounds: Int = 20,
)
