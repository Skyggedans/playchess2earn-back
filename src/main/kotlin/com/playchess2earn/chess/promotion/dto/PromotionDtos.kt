package com.playchess2earn.chess.promotion.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.promotion.AttemptsRule
import com.playchess2earn.chess.promotion.EligibilityRule
import com.playchess2earn.chess.promotion.OddsView
import com.playchess2earn.chess.promotion.PawnPromotionConfig
import com.playchess2earn.chess.promotion.PromotionCampaign
import com.playchess2earn.chess.promotion.PromotionMechanic
import com.playchess2earn.chess.promotion.PromotionPayoutType
import com.playchess2earn.chess.promotion.TierPrize
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.math.BigDecimal

/*
 * Every time on the wire is epoch milliseconds: there is no jsr310 module, so
 * an Instant on a response is a 500 the moment it is non-null.
 */

/** A live campaign as the list shows it, with the caller's standing when signed in. */
data class PromotionSummaryDto(
    val id: Long,
    val name: String,
    val description: String,
    val artUrl: String?,
    val mechanic: PromotionMechanic,
    val startsAt: Long,
    val endsAt: Long,
    /** Null for a guest. */
    val progress: PromotionProgressDto?,
)

/** Where the caller stands: games counted, why the others were not, and pawns. */
data class PromotionProgressDto(
    val counted: Int,
    val required: Int,
    val distinctOpponents: Int,
    val requiredDistinctOpponents: Int,
    val eligible: Boolean,
    /** Rounds left out, by `PromotionExclusionReason`; reasons with none are absent. */
    val excluded: Map<String, Int>,
    val pawnsEarned: Int,
    val pawnsUsed: Int,
    val pawnsAvailable: Int,
    val attemptsToday: Int,
    val dailyCap: Int?,
    /** Counted games still to play for the next pawn; null when no more can be earned. */
    val gamesToNextPawn: Int?,
    /** Whether a start would be accepted right now, gates aside. */
    val canStart: Boolean,
    /** The attempt still on the board, if any — start resumes it. */
    val openAttemptId: Long?,
)

/** One line of the prize table, as published. */
data class PrizeLineDto(
    val tier: String,
    val kind: String,
    val amountUsd: BigDecimal?,
    /** AI analysis credits paid instead once the tier's cap or the budget is spent; null = a trophy. */
    val fallbackCredits: Int?,
)

/** A recent promotion, for the feed. */
data class WinnerDto(
    /**
     * Masked ("Mo***n") unless the winner turned on `showInPromoWinners` in
     * their settings.
     */
    val nickname: String,
    val masked: Boolean,
    val tier: String,
    val amountUsd: BigDecimal,
    /** AI analysis credits, when a cap or the budget paid those instead of cash. */
    val credits: Int?,
    val wonAt: Long,
)

data class PromotionDetailDto(
    val id: Long,
    val name: String,
    val description: String,
    val artUrl: String?,
    val mechanic: PromotionMechanic,
    val status: String,
    val startsAt: Long,
    val endsAt: Long,
    val live: Boolean,
    val wageringMultiplier: Int,
    val bonusExpiryDays: Int,
    val prizes: List<PrizeLineDto>,
    /** Computed from the draw's own config. */
    val odds: OddsView,
    val winners: List<WinnerDto>,
    val progress: PromotionProgressDto?,
)

data class PromotionStepDto(
    val stepNumber: Int,
    val fromRank: Int,
    val toRank: Int,
    /** `ADVANCE`, `GIFT` or `CAPTURED`. */
    val outcome: String,
    /** 0..9999, the server's roll against the step's odds — published for audit. */
    val roll: Int,
    val promotedTier: String?,
)

data class PromotionPrizeDto(
    val tier: String,
    /** `CASH`, `AI_CREDITS` or `TROPHY`. */
    val kind: String,
    val amountUsd: BigDecimal,
    /** AI analysis credits paid; null unless [kind] is `AI_CREDITS`. */
    val credits: Int?,
    /** Why a cash tier paid credits or a trophy: `TIER_CAP` or `BUDGET_EXHAUSTED`. */
    val fallbackReason: String?,
    /** The bonus on the bonus balance it was paid as. */
    val bonusGrantId: Long?,
)

data class PromotionAttemptDto(
    val id: Long,
    val campaignId: Long,
    val clientAttemptId: String,
    /** `IN_PROGRESS`, `CAPTURED` or `PROMOTED`. */
    val status: String,
    val rank: Int,
    val promotedTier: String?,
    val startedAt: Long,
    val finishedAt: Long?,
    val steps: List<PromotionStepDto>,
    val prizes: List<PromotionPrizeDto>,
)

/** What one step did, with the attempt as it now stands. */
data class PromotionStepResultDto(
    val step: PromotionStepDto,
    /** What this step paid: a gift, a promoted piece, both, or nothing. */
    val prizes: List<PromotionPrizeDto>,
    val attempt: PromotionAttemptDto,
)

data class StartAttemptRequest(
    /** The client's own key for this start; a retry with it hands back the same attempt. */
    @param:JsonProperty("clientAttemptId")
    @field:NotBlank
    @field:Size(max = 64)
    val clientAttemptId: String,
)

data class StepRequest(
    /** The client's own key for this step; a retry with it hands back the same result. */
    @param:JsonProperty("clientStepId")
    @field:NotBlank
    @field:Size(max = 64)
    val clientStepId: String,
)

/** What an admin writes a campaign with. */
data class PromotionCampaignRequest(
    @param:JsonProperty("name")
    @field:NotBlank
    @field:Size(max = 120)
    val name: String,
    @param:JsonProperty("description")
    @field:Size(max = 5000)
    val description: String = "",
    @param:JsonProperty("artUrl")
    @field:Size(max = 1024)
    val artUrl: String? = null,
    /** Epoch milliseconds, UTC. */
    @param:JsonProperty("startsAt")
    val startsAt: Long,
    /** Epoch milliseconds, UTC, exclusive. */
    @param:JsonProperty("endsAt")
    val endsAt: Long,
    @param:JsonProperty("mechanic")
    val mechanic: PromotionMechanic = PromotionMechanic.PAWN_PROMOTION,
    @param:JsonProperty("eligibility")
    val eligibility: EligibilityRule,
    @param:JsonProperty("attempts")
    val attempts: AttemptsRule,
    @param:JsonProperty("prizes")
    val prizes: List<TierPrize>,
    /** Required when [mechanic] is PAWN_PROMOTION. */
    @param:JsonProperty("pawnPromotion")
    val pawnPromotion: PawnPromotionConfig? = null,
    @param:JsonProperty("budgetUsd")
    val budgetUsd: BigDecimal = BigDecimal.ZERO,
    @param:JsonProperty("payoutType")
    val payoutType: PromotionPayoutType = PromotionPayoutType.BONUS,
    @param:JsonProperty("wageringMultiplier")
    val wageringMultiplier: Int = 0,
    /** Days a prize's bonus stays held before an unconverted one is voided, 1..365. */
    @param:JsonProperty("bonusExpiryDays")
    val bonusExpiryDays: Int = PromotionCampaign.DEFAULT_BONUS_EXPIRY_DAYS,
    @param:JsonProperty("allowedCountries")
    val allowedCountries: List<String> = emptyList(),
    @param:JsonProperty("blockedCountries")
    val blockedCountries: List<String> = emptyList(),
)

/** A campaign as the admin page reads it: everything, rules included. */
data class AdminPromotionCampaignDto(
    val id: Long,
    val name: String,
    val description: String,
    val artUrl: String?,
    val status: String,
    val mechanic: PromotionMechanic,
    val startsAt: Long,
    val endsAt: Long,
    val eligibility: EligibilityRule,
    val attempts: AttemptsRule,
    val prizes: List<TierPrize>,
    val pawnPromotion: PawnPromotionConfig,
    val budgetUsd: BigDecimal,
    val budgetUsedUsd: BigDecimal,
    val payoutType: PromotionPayoutType,
    val wageringMultiplier: Int,
    val bonusExpiryDays: Int,
    val allowedCountries: List<String>,
    val blockedCountries: List<String>,
    val odds: OddsView,
    val activatedAt: Long?,
    val closedAt: Long?,
)

data class PromotionTierStatsDto(
    val tier: String,
    /** What the table configures it to pay. */
    val configuredKind: String?,
    val issueCap: Int?,
    val issuedCash: Long,
    val issuedTrophy: Long,
    val issuedCredits: Long,
    /** Credits and trophies that were configured as cash: a cap or the budget turned them. */
    val fallbacks: Long,
    val paidUsd: BigDecimal,
    val creditsGranted: Long,
)

data class PromotionStatsDto(
    val campaignId: Long,
    val status: String,
    val budgetUsd: BigDecimal,
    val budgetUsedUsd: BigDecimal,
    val budgetLeftUsd: BigDecimal,
    val participants: Long,
    val attemptsStarted: Long,
    val attemptsInProgress: Long,
    val attemptsCaptured: Long,
    val attemptsPromoted: Long,
    val tiers: List<PromotionTierStatsDto>,
)
