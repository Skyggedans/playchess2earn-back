package com.playchess2earn.chess.game.dto

/**
 * One UTC calendar day of a player's rounds, by what was at stake (EG-812).
 *
 * [staked] carried a bet, [rated] carried none but counted for rating (a free
 * tournament game), [casual] neither — the free games the strip under the
 * rating chart exists to show.
 */
data class ProfileActivityDayDto(
    /** ISO `yyyy-MM-dd`, the day in UTC. */
    val date: String,
    val staked: Int,
    val rated: Int,
    val casual: Int,
)
