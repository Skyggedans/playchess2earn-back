package com.playchess2earn.chess.money.dto

import java.math.BigDecimal

/** One bonus on the player's bonus balance and how far its wagering has come (EG-815). */
data class BonusGrantDto(
    val id: Long,
    val amountUsd: BigDecimal,
    val wageringRequiredUsd: BigDecimal,
    val wageredUsd: BigDecimal,
    /** `ACTIVE` while held, `CONVERTED` once it reached available, `EXPIRED` if voided unconverted. */
    val status: String,
    /** What paid it, e.g. `PromotionPrize`. */
    val source: String,
    /** Epoch milliseconds. */
    val grantedAt: Long?,
    /** Epoch milliseconds; null while held. */
    val convertedAt: Long?,
    /** Epoch milliseconds: when a held grant is voided; null = never. */
    val expiresAt: Long?,
)

/** The bonus balance: what is held, and each grant behind it. */
data class BonusBalanceDto(
    /** The sum of the ACTIVE grants: given, not yet withdrawable. */
    val heldUsd: BigDecimal,
    val grants: List<BonusGrantDto>,
)
