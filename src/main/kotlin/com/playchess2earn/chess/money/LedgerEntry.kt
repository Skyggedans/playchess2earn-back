package com.playchess2earn.chess.money

import java.math.BigDecimal
import java.time.Instant

/**
 * One person's money under one reference: the exact slice of the ledger a
 * statement asks for.
 *
 * All three parts, never fewer. Reserve and release types are shared by every
 * holder of a reference — a tournament's escrow holds the organizer's fund,
 * each entrant's fee and a brand's boost under the same id — so a reference
 * alone would read somebody else's money as the asker's. The user is what
 * keeps a brand's statement to the balance it actually held.
 */
data class LedgerLeg(
    val referenceType: String,
    val referenceId: String,
    val userId: Long,
)

/**
 * A ledger row as a statement shows it: when, whose, what kind, how much and
 * against what.
 *
 * [amount] is the row's own signed change to available (− out, + back), so a
 * list of these sums to what the holder's balance moved. [nickname] rides
 * along because a statement names the person whose money moved; reading it
 * here saves the caller a lookup per row.
 */
data class LedgerEntry(
    val id: Long,
    val at: Instant,
    val userId: Long,
    val nickname: String,
    val type: BalanceTxType,
    val amount: BigDecimal,
    val referenceType: String,
    val referenceId: String,
)
