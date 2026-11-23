package com.playchess2earn.chess.analysis.dto

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import java.math.BigDecimal

/** One credit pack on sale (EG-807). [priceUsd] is in whole cents, off the wallet's USD balance. */
data class AnalysisCreditPackDto(
    val id: String,
    val credits: Int,
    val priceUsd: BigDecimal,
)

/** `GET /analysis/credits`: the caller's credits and the packs on sale (EG-807). */
data class AnalysisCreditsDto(
    val balance: Int,
    /** Coach questions one credit buys on a round. */
    val questionsPerCredit: Int,
    val packs: List<AnalysisCreditPackDto>,
)

/** `POST /analysis/credits/purchase` (EG-807). */
data class AnalysisCreditPurchaseDto(
    @param:JsonProperty("packId")
    @field:NotBlank(message = "required")
    val packId: String?,
    /**
     * Made by the client once per purchase and sent again on a retry: the
     * same key buys the pack once, however many times it arrives.
     */
    @param:JsonProperty("idempotencyKey")
    @field:NotNull(message = "required")
    @field:Pattern(regexp = "[A-Za-z0-9_-]{8,64}", message = "format")
    val idempotencyKey: String?,
)

/** What a purchase left: the credits now, and the wallet's available balance. */
data class AnalysisCreditPurchaseResultDto(
    val balance: Int,
    val credits: Int,
    val priceUsd: BigDecimal,
    val availableUsd: BigDecimal,
    /** True when the key had already bought the pack and nothing moved this time. */
    val replayed: Boolean,
)

/** `POST /game/{gameId}/analysis/unlock` (EG-807). */
data class AnalysisUnlockRequestDto(
    /** The round to unlock; the game's current one when absent. */
    @param:JsonProperty("round")
    val round: Int? = null,
)

/** Where the caller stands on one round's AI analysis (EG-807). */
data class AnalysisUnlockDto(
    val unlocked: Boolean,
    /** Coach questions left on the round; 0 when it is not unlocked. */
    val questionsLeft: Int,
    /** The caller's credits. */
    val creditBalance: Int,
    val questionsPerCredit: Int,
)
