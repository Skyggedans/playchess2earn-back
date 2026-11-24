package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.analysis.AnalysisCreditService
import com.playchess2earn.chess.money.BonusService
import com.playchess2earn.chess.user.User
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration

/**
 * Issues what a step won (EG-815), under the campaign's row lock.
 *
 * Every cash prize is decided with the campaign locked — the tier's issue cap
 * counted and the budget read under it — so two players promoting at the same
 * moment can neither both take the last capped queen nor both spend the last
 * of the budget. The caller holds the attempt's lock already; attempt, then
 * campaign, then the player's credit account is the one order anything here
 * takes them in.
 *
 * A cash tier whose cap is reached, or whose amount would take the campaign
 * past its budget, pays its `fallbackCredits` in AI analysis credits instead
 * (EG-807's credit service, a `PROMO` entry keyed by the prize), or a
 * [PrizeKind.TROPHY] when the tier names none: the win is still recorded and
 * shown, it pays no money. Either way the reason is kept.
 */
@Service
class PromotionPrizeService(
    private val campaignRepository: PromotionCampaignRepository,
    private val prizeRepository: PromotionPrizeRepository,
    private val bonusService: BonusService,
    private val analysisCreditService: AnalysisCreditService,
    private val clock: Clock,
) {
    @Transactional
    fun issue(
        campaignId: Long,
        attempt: PromotionAttempt,
        step: PromotionStep,
        tier: PrizeTier,
        user: User,
    ): PromotionPrize {
        val campaign =
            checkNotNull(campaignRepository.findCampaignForUpdate(campaignId)) { "Campaign $campaignId vanished under its own attempt" }
        val line = campaign.prizeFor(tier)

        if (line == null || line.kind != PrizeKind.CASH) {
            return prizeRepository.save(prize(campaign, attempt, step, tier, PrizeKind.TROPHY, null, null))
        }

        val amount = checkNotNull(line.amountUsd) { "Cash tier $tier of campaign $campaignId has no amount" }
        val fallback =
            when {
                line.issueCap != null &&
                    prizeRepository.countByCampaignIdAndTierAndKind(campaignId, tier, PrizeKind.CASH) >= line.issueCap -> {
                    PrizeFallbackReason.TIER_CAP
                }

                campaign.budgetUsedUsd.add(amount) > campaign.budgetUsd -> {
                    PrizeFallbackReason.BUDGET_EXHAUSTED
                }

                else -> {
                    null
                }
            }

        if (fallback != null) return fallBack(campaign, attempt, step, line, amount, fallback)

        val _ = campaignRepository.saveAndFlush(campaign.copy(budgetUsedUsd = campaign.budgetUsedUsd.add(amount)))

        val saved = prizeRepository.save(prize(campaign, attempt, step, tier, PrizeKind.CASH, amount, null, paid = amount))
        val grant =
            bonusService.grant(
                user = user,
                amount = amount,
                wageringMultiplier = campaign.wageringMultiplier,
                referenceType = REF_PROMOTION_PRIZE,
                referenceId = saved.id!!.toString(),
                expiresAt = clock.instant().plus(Duration.ofDays(campaign.bonusExpiryDays.toLong())),
            )

        return prizeRepository.save(saved.copy(bonusGrantId = grant.id))
    }

    private fun fallBack(
        campaign: PromotionCampaign,
        attempt: PromotionAttempt,
        step: PromotionStep,
        line: TierPrize,
        amount: BigDecimal,
        reason: PrizeFallbackReason,
    ): PromotionPrize {
        val credits = line.fallbackCredits

        log.info("Campaign {} {} for user {} falls back ({}): {} credits", campaign.id, line.tier, attempt.userId, reason, credits ?: 0)

        if (credits == null) return prizeRepository.save(prize(campaign, attempt, step, line.tier, PrizeKind.TROPHY, amount, reason))

        val saved = prizeRepository.save(prize(campaign, attempt, step, line.tier, PrizeKind.AI_CREDITS, amount, reason, credits = credits))
        val _ = analysisCreditService.grantPromotional(attempt.userId, credits, "$REF_PROMOTION_PRIZE:${saved.id}")

        return saved
    }

    private fun prize(
        campaign: PromotionCampaign,
        attempt: PromotionAttempt,
        step: PromotionStep,
        tier: PrizeTier,
        kind: PrizeKind,
        configured: BigDecimal?,
        fallback: PrizeFallbackReason?,
        paid: BigDecimal = BigDecimal.ZERO,
        credits: Int? = null,
    ): PromotionPrize =
        PromotionPrize(
            campaignId = campaign.id!!,
            attemptId = attempt.id!!,
            stepId = step.id!!,
            userId = attempt.userId,
            tier = tier,
            kind = kind,
            configuredAmountUsd = configured,
            paidAmountUsd = paid,
            fallbackReason = fallback,
            credits = credits,
        )

    companion object {
        /** The bonus reference, and the credit key prefix, of a promotion prize: `PromotionPrize`/<prize id>. */
        const val REF_PROMOTION_PRIZE = "PromotionPrize"

        private val log = LoggerFactory.getLogger(PromotionPrizeService::class.java)
    }
}
