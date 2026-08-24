package com.playchess2earn.chess.money.dto

import java.math.BigDecimal

/**
 * Lifetime winnings for one player's public profile.
 *
 * A single aggregate and nothing else: the profile header shows one figure, and
 * anything per-transaction here would be the wallet's business rather than a
 * visitor's.
 */
data class UserEarningsDto(
    val userId: Long,
    val totalUsd: BigDecimal,
    val currency: String = "USD",
)
