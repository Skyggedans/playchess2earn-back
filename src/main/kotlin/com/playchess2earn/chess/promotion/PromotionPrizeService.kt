package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.money.BonusService
import com.playchess2earn.chess.user.User
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * Issues what a step won (EG-815), under the campaign's row lock.
 *
 * Every cash prize is decided with the campaign locked — the tier's issue cap
 * counted and the budget read under it — so two players promoting at the same
 * moment can neither both take the last capped queen nor both spend the last
 * of the budget. The caller holds the attempt's lock already; attempt then
 * campaign is the one order anything here takes them in.
 *
 * A cash tier whose cap is reached, or whose amount would take the campaign
 * past its budget, is issued as a [PrizeKind.TROPHY] carrying the reason: the
 * win is still recorded and shown, it pays nothing. Analysis credits would be
 * the natural non-cash fallback once EG-807's credit service is on main.
 */
@Service
class PromotionPrizeService(
    private val campaignRepository: PromotionCampaignRepository,
    private val prizeRepository: PromotionPrizeRepository,
    private val bonusService: BonusService,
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

        if (line == null || line.kind == PrizeKind.TROPHY) {
            return prizeRepository.save(prize(campaign, attempt, step, tier, PrizeKind.TROPHY, null, BigDecimal.ZERO, null))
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

        if (fallback != null) {
            log.info("Campaign {} {} for user {} falls back to a trophy: {}", campaignId, tier, user.id, fallback)

            return prizeRepository.save(prize(campaign, attempt, step, tier, PrizeKind.TROPHY, amount, BigDecimal.ZERO, fallback))
        }

        val _ = campaignRepository.saveAndFlush(campaign.copy(budgetUsedUsd = campaign.budgetUsedUsd.add(amount)))

        val saved = prizeRepository.save(prize(campaign, attempt, step, tier, PrizeKind.CASH, amount, amount, null))
        val grant =
            bonusService.grant(
                user = user,
                amount = amount,
                wageringMultiplier = campaign.wageringMultiplier,
                referenceType = REF_PROMOTION_PRIZE,
                referenceId = saved.id!!.toString(),
            )

        return prizeRepository.save(saved.copy(bonusGrantId = grant.id))
    }

    private fun prize(
        campaign: PromotionCampaign,
        attempt: PromotionAttempt,
        step: PromotionStep,
        tier: PrizeTier,
        kind: PrizeKind,
        configured: BigDecimal?,
        paid: BigDecimal,
        fallback: PrizeFallbackReason?,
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
        )

    companion object {
        /** The bonus reference of a promotion prize: `PromotionPrize`/<prize id>. */
        const val REF_PROMOTION_PRIZE = "PromotionPrize"

        private val log = LoggerFactory.getLogger(PromotionPrizeService::class.java)
    }
}
