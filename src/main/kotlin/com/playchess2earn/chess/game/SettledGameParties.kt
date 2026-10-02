package com.playchess2earn.chess.game

import java.math.BigDecimal

/**
 * Who played a game, who won it, and what it settled for — the flat projection
 * the Tribunal needs to work out whom a guilty verdict owes money to.
 *
 * A projection rather than the [Game] entity, and it sits at the module root so
 * it is exposed: `tribunal` already depends on `game` (for the recent-opponent
 * exclusion when drawing a panel), but it has no business loading a whole game
 * graph — moves, lobby, evaluations and all — to answer two questions. Every
 * field here is denormalised onto `games` itself, so nothing from `lobby`
 * crosses the boundary either.
 *
 * [settled] is the snapshot taken when the result was decided: "the ledger
 * actually moved for this game". It is what a refund must gate on — NOT the live
 * `money.enforce` flag, which says what the platform does today and would both
 * repay games where no money ever changed hands and skip games that settled
 * before enforcement was turned off.
 *
 * [roundNumber] is the round these figures are about, and [whiteRatingDelta] /
 * [blackRatingDelta] what that round did to each seat's rating — null for a
 * casual round, for one rated before rounds kept their own numbers, and on the
 * games row's own record, which sums the series.
 */
data class SettledGameParties
    @JvmOverloads
    constructor(
        val gameId: String,
        val whiteNickname: String?,
        val blackNickname: String?,
        val winnerSide: GameSide?,
        val stakeAmount: BigDecimal?,
        val rakeAmount: BigDecimal?,
        val settled: Boolean?,
        val roundNumber: Int? = null,
        val whiteRatingDelta: Int? = null,
        val blackRatingDelta: Int? = null,
    )
