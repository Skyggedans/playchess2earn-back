package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind
import com.playchess2earn.chess.shared.responsible.ResponsibleRefusal
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Decides whether a player's own settings stop them depositing or staking.
 *
 * The same triangle `CryptoWithdrawalService` uses: one place computes the
 * refusal, the status endpoint reports the very rule a submission is judged by,
 * and so the form can never offer what the server will turn down.
 *
 * A break is checked before a limit. Both refuse, but they refuse differently —
 * a limit is about this request and a smaller amount goes through, a break is
 * about the account and nothing about the request can fix it — and the client
 * draws a different panel for each.
 */
@Service
class ResponsibleEnforcementService(
    private val responsibleLimitsService: ResponsibleLimitsService,
    private val responsibleBreakService: ResponsibleBreakService,
    private val responsibleUsageService: ResponsibleUsageService,
    private val responsibleProperties: ResponsibleProperties,
) {
    fun stakeRefusal(userId: Long, betUsd: BigDecimal): ResponsibleRefusal? {
        if (!responsibleProperties.enforce || betUsd <= BigDecimal.ZERO) return null

        breakRefusal(userId)?.let { return it }

        val now = Instant.now()
        val limits = responsibleLimitsService.effectiveLimits(userId, now).associateBy { it.field }
        val stakeCap = limits[ResponsibleLimitField.STAKE_PER_GAME]?.capUsd

        if (stakeCap != null && betUsd > stakeCap) {
            return ResponsibleRefusal(
                ApiErrorCode.RG_STAKE_LIMIT,
                "That stake is over the per-game limit you set",
            )
        }

        LOSS_FIELDS.forEach { field ->
            val cap = limits[field]?.capUsd ?: return@forEach
            val used = responsibleUsageService.usedUsd(userId, field, now) ?: return@forEach

            // At the cap, not merely past it: "when reached, money games pause".
            if (used >= cap) {
                return ResponsibleRefusal(
                    ApiErrorCode.RG_LOSS_LIMIT,
                    "You have reached the loss limit you set",
                )
            }
        }

        return null
    }

    fun depositRefusal(
        userId: Long,
        amountUsd: BigDecimal,
        alreadyPromisedUsd: BigDecimal,
    ): ResponsibleRefusal? {
        if (!responsibleProperties.enforce) return null

        breakRefusal(userId)?.let { return it }

        if (amountUsd <= BigDecimal.ZERO) return null

        val now = Instant.now()
        val limits = responsibleLimitsService.effectiveLimits(userId, now).associateBy { it.field }

        DEPOSIT_FIELDS.forEach { field ->
            val cap = limits[field]?.capUsd ?: return@forEach
            val used = responsibleUsageService.usedUsd(userId, field, now) ?: return@forEach

            if (used + alreadyPromisedUsd + amountUsd > cap) {
                return ResponsibleRefusal(
                    ApiErrorCode.RG_DEPOSIT_LIMIT,
                    "That deposit would pass the limit you set",
                )
            }
        }

        return null
    }

    /**
     * Refuses a purchase from the balance (EG-807) during a timeout or a
     * self-exclusion, under the codes a stake is refused with: the money side
     * of the account is paused, whatever it would be spent on.
     */
    fun purchaseRefusal(userId: Long): ResponsibleRefusal? {
        if (!responsibleProperties.enforce) return null

        return breakRefusal(userId)
    }

    /**
     * The remaining room on every deposit cap, so the deposit form can draw the
     * bar and name the amount left rather than guess at it.
     */
    fun depositHeadroom(userId: Long, now: Instant = Instant.now()): List<DepositHeadroom> {
        val limits = responsibleLimitsService.effectiveLimits(userId, now).associateBy { it.field }

        return DEPOSIT_FIELDS.mapNotNull { field ->
            val cap = limits[field]?.capUsd ?: return@mapNotNull null
            val used = responsibleUsageService.usedUsd(userId, field, now) ?: BigDecimal.ZERO
            val period = field.period ?: return@mapNotNull null

            DepositHeadroom(
                field = field,
                capUsd = cap,
                usedUsd = used,
                remainingUsd = (cap - used).max(BigDecimal.ZERO),
                resetsAt = Date.from(ResponsibleWindows.end(period, now)),
                setAt = limits[field]?.setAt,
            )
        }
    }

    private fun breakRefusal(userId: Long): ResponsibleRefusal? {
        val standing = responsibleBreakService.activeBreak(userId) ?: return null

        return when (standing.kind) {
            ResponsibleBreakKind.TIMEOUT -> ResponsibleRefusal(
                ApiErrorCode.RG_TIMEOUT_ACTIVE,
                "Money play is paused until your timeout ends",
            )

            ResponsibleBreakKind.SELF_EXCLUSION -> ResponsibleRefusal(
                ApiErrorCode.RG_SELF_EXCLUDED,
                "The money side of this account is closed",
            )
        }
    }

    private companion object {
        val DEPOSIT_FIELDS = listOf(
            ResponsibleLimitField.DEPOSIT_DAILY,
            ResponsibleLimitField.DEPOSIT_WEEKLY,
            ResponsibleLimitField.DEPOSIT_MONTHLY,
        )

        val LOSS_FIELDS = listOf(
            ResponsibleLimitField.LOSS_DAILY,
            ResponsibleLimitField.LOSS_WEEKLY,
        )
    }
}

/** One deposit cap and what is left of it this period. */
data class DepositHeadroom(
    val field: ResponsibleLimitField,
    val capUsd: BigDecimal,
    val usedUsd: BigDecimal,
    val remainingUsd: BigDecimal,
    val resetsAt: Date,
    val setAt: Date?,
)
