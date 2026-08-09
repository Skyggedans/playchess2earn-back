package com.playchess2earn.chess.money

import java.math.BigDecimal

/**
 * What a finished staked game was worth, as computed by [MoneyService.settle].
 *
 * Reported whether or not the ledger moved: the arithmetic is what the result
 * screen shows, and [settled] tells the caller whether balances actually
 * changed (they do not when `money.enforce` is off, or when the escrow was
 * already released by an earlier settlement of the same game).
 *
 * [rake] is zero on a draw — both stakes are simply refunded.
 */
data class SettlementSummary(
    val stake: BigDecimal,
    val rake: BigDecimal,
    val settled: Boolean,
) {
    /** What the winner is credited on top of their own returned stake. */
    val winnerCredit: BigDecimal
        get() = stake.subtract(rake)
}
