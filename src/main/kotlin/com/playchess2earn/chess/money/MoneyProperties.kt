package com.playchess2earn.chess.money

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal


/**
 * Off-chain balance economics and the master enforcement switch.
 *
 * [enforce] gates whether [MoneyService] actually moves money. It defaults to
 * `false` so the ledger can ship and be exercised by tests while paid games keep
 * behaving exactly as they do today (the old permissive stub). It is flipped to
 * `true` only once the deposit chain (Stages 1–2) can fund balances — before
 * that, real enforcement would reject every paid game, because no balance is
 * funded yet.
 *
 * It is read per call, so flipping it with money escrowed leaves a pot whose
 * entries were taken under one setting and settled under the other, which does
 * not balance either way round. No code can repair that: the money was never
 * moved. It is an operational rule instead — `docs/money-enforcement.md`.
 */
@ConfigurationProperties(prefix = "money")
data class MoneyProperties(
    val enforce: Boolean = false,

    /** Flat penalty charged when a player cancels a game in progress. */
    val cancelPenalty: BigDecimal = BigDecimal("1.00"),

    /** House cut taken from the pot on settlement, as a fraction (0.05 = 5%). */
    val settlementRake: BigDecimal = BigDecimal("0.05"),
) {
    /** [settlementRake] in basis points, the unit every client reads it in. */
    val settlementRakeBps: Int
        get() = settlementRake.multiply(BigDecimal(BPS_SCALE)).toInt()

    private companion object {
        /** A rate of 1 == 10 000 basis points. */
        const val BPS_SCALE = 10_000
    }
}
