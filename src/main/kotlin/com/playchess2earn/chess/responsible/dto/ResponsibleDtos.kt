package com.playchess2earn.chess.responsible.dto

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotBlank
import java.math.BigDecimal

/** A raise still inside its 24 hours. */
data class ResponsiblePendingRaiseDto(
    @param:JsonProperty("toUsd") val toUsd: BigDecimal?,
    @param:JsonProperty("effectiveAt") val effectiveAt: Long,
)

/**
 * One limit, and everything the screen draws about it.
 *
 * [resetsAt] is a moment, not a duration: the client counts down to it, so a
 * page left open overnight does not go on claiming "in 5 h 58 m".
 *
 * [options] is served rather than hardcoded in the client — the server has to
 * validate against the ladder anyway, and one source beats two.
 */
data class ResponsibleLimitDto(
    @param:JsonProperty("field") val field: String,
    /** Null = No limit. */
    @param:JsonProperty("capUsd") val capUsd: BigDecimal?,
    /** Null for the stake cap — a per-game limit has no usage bar. */
    @param:JsonProperty("usedUsd") val usedUsd: BigDecimal?,
    @param:JsonProperty("remainingUsd") val remainingUsd: BigDecimal?,
    @param:JsonProperty("resetsAt") val resetsAt: Long?,
    @param:JsonProperty("setAt") val setAt: Long?,
    @param:JsonProperty("pending") val pending: ResponsiblePendingRaiseDto?,
    @param:JsonProperty("options") val options: List<BigDecimal?>,
)

/** The pause in force, if any. */
data class ResponsibleBreakDto(
    @param:JsonProperty("kind") val kind: String,
    @param:JsonProperty("startedAt") val startedAt: Long,
    /** Null = permanent. */
    @param:JsonProperty("endsAt") val endsAt: Long?,
    /** When reopening may first be asked for; null when there is no way back. */
    @param:JsonProperty("reopenableFrom") val reopenableFrom: Long?,
    @param:JsonProperty("reopenRequestedAt") val reopenRequestedAt: Long?,
    @param:JsonProperty("reopenEffectiveAt") val reopenEffectiveAt: Long?,
    @param:JsonProperty("payoutState") val payoutState: String?,
    @param:JsonProperty("payoutAmountUsd") val payoutAmountUsd: BigDecimal?,
    @param:JsonProperty("payoutWithdrawalId") val payoutWithdrawalId: Long?,
)

/**
 * Everything the responsible-play screen needs, in one response.
 *
 * Limits and the break travel together deliberately: drawn from two requests,
 * the timeout banner and the cards could disagree about whether a pause is on.
 *
 * [lossLimitsAdvisory] is true when the ledger those limits are measured
 * against is not being written — with `money.enforce` off a loss limit cannot
 * fire, and the screen must not claim an enforcement that is not happening.
 */
data class ResponsibleStatusDto(
    @param:JsonProperty("limits") val limits: List<ResponsibleLimitDto>,
    @param:JsonProperty("realityCheckMinutes") val realityCheckMinutes: Int?,
    @param:JsonProperty("realityCheckOptions") val realityCheckOptions: List<Int>,
    @param:JsonProperty("timeoutDays") val timeoutDays: List<Int>,
    @param:JsonProperty("selfExclusionMonths") val selfExclusionMonths: List<Int>,
    @param:JsonProperty("activeBreak") val activeBreak: ResponsibleBreakDto?,
    @param:JsonProperty("lossLimitsAdvisory") val lossLimitsAdvisory: Boolean,
    /**
     * A per-game stake ceiling the PLATFORM imposes because of the account's
     * reputation band, or null when none applies.
     *
     * Reported beside [limits] rather than inside it, because it is categorically
     * different: the limits in that list are the player's own and the screen lets
     * them be edited, and a cap they cannot move must not appear among them. The
     * staking form takes the lower of the two.
     *
     * Here at all because of the doctrine `ResponsiblePlayPort` states: every
     * number a refusal panel draws comes from the status payload, never out of an
     * error body — so the form can decline before the request rather than after.
     */
    @param:JsonProperty("platformStakeCapUsd") val platformStakeCapUsd: BigDecimal? = null,
)

/** The numbers the reality-check reminder prints. */
data class ResponsibleSessionPulseDto(
    @param:JsonProperty("sinceEpochMs") val sinceEpochMs: Long,
    @param:JsonProperty("moneyGames") val moneyGames: Long,
    /** Signed. Negative is down. */
    @param:JsonProperty("netResultUsd") val netResultUsd: BigDecimal,
)

/**
 * One field at a time, on purpose: each select on the screen saves itself, and
 * a whole-object replace could quietly reset the five limits nobody touched.
 */
data class ResponsibleLimitUpdateDto(
    @param:JsonProperty("field")
    @field:NotBlank
    val field: String,
    @param:JsonProperty("capUsd")
    @field:DecimalMin(value = "0.01", message = "")
    @field:Digits(integer = 16, fraction = 2)
    val capUsd: BigDecimal? = null,
)

data class ResponsibleRealityCheckDto(
    /** Null = Off. */
    @param:JsonProperty("minutes") val minutes: Int? = null,
)

/**
 * Starts a break. [days] for a timeout, [months] for a self-exclusion — null
 * months on a self-exclusion means permanent.
 */
data class ResponsibleBreakCreateDto(
    @param:JsonProperty("kind")
    @field:NotBlank
    val kind: String,
    @param:JsonProperty("days") val days: Int? = null,
    @param:JsonProperty("months") val months: Int? = null,
)
