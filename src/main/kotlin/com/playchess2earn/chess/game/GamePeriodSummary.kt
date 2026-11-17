package com.playchess2earn.chess.game

import java.math.BigDecimal

/**
 * A player's finished rounds over a window, from their own seat — what
 * [GamePerformanceService.summaryBetween] reads for the weekly digest
 * (EG-765).
 *
 * [net] is what the rounds moved for the player under the shared rule in
 * `RoundSeatSql`, so it agrees with the performance panel and the profile.
 */
data class GamePeriodSummary(
    val played: Int,
    val wins: Int,
    val losses: Int,
    val draws: Int,
    val ratingDelta: Int,
    val net: BigDecimal,
) {
    val isEmpty: Boolean
        get() = played == 0

    companion object {
        val EMPTY = GamePeriodSummary(played = 0, wins = 0, losses = 0, draws = 0, ratingDelta = 0, net = BigDecimal.ZERO)
    }
}
