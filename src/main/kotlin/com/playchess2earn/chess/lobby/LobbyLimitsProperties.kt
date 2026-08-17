package com.playchess2earn.chess.lobby

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Ceilings on how much two accounts may transact with each other.
 *
 * These are rate limits, not detectors: they do not decide anybody is cheating,
 * they make the industrial version of chip-dumping cost time. Ten staked boards
 * a day against one specific person is generous for honest play and useless as
 * a money channel.
 */
@ConfigurationProperties(prefix = "lobby.limits")
data class LobbyLimitsProperties(
    val enabled: Boolean = true,
    /**
     * Staked direct challenges the same two accounts may set up in 24 hours.
     *
     * Counts **challenges, not boards** — a rematch reuses the lobby row rather
     * than creating one — so this alone does not bound how much two people can
     * play. `game.max-staked-rounds` is the other half.
     */
    val maxStakedChallengesPerPairPerDay: Int = 10,
)
