package com.playchess2earn.chess.promotion

import java.math.BigDecimal
import java.math.RoundingMode

/** One step's odds as published: probabilities in 0..1. */
data class StepOddsView(
    val fromRank: Int,
    val capture: Double,
    val gift: Double,
    val advance: Double,
    /** The chance a fresh pawn gets this far at all. */
    val reach: Double,
)

/** A piece's odds as published, per attempt. */
data class TierOddsView(
    val tier: PrizeTier,
    val kind: PrizeKind,
    val amountUsd: BigDecimal?,
    /** Credits paid instead once the tier's cap or the budget is spent; null = a trophy. */
    val fallbackCredits: Int?,
    /** Per attempt: reaching the eighth rank times this piece's weight share. */
    val probability: Double,
)

/** Everything a campaign publishes about its draw, computed from its config. */
data class OddsView(
    val steps: List<StepOddsView>,
    val promotion: Double,
    val tiers: List<TierOddsView>,
    /** Gifts a fresh pawn picks up on average before it is captured or promoted. */
    val expectedGifts: Double,
    /** Expected cash per attempt at the table's prices, before caps and budget. */
    val expectedCashUsd: BigDecimal,
)

/**
 * The odds a campaign publishes, worked out from the same config the draw
 * reads — never typed in by hand, so the page cannot promise what the server
 * does not do.
 *
 * They are the odds of the draw itself. A tier whose cap or whose budget is
 * spent pays a trophy instead of cash ([PrizeFallbackReason]); the chance of
 * landing on it does not change.
 */
object PublishedOdds {
    fun of(
        config: PawnPromotionConfig,
        prizes: List<TierPrize>,
    ): OddsView {
        var reach = 1.0
        var expectedGifts = 0.0
        val steps =
            config.steps.mapIndexed { index, odds ->
                val capture = odds.captureBps.toDouble() / StepOdds.BPS
                val gift = odds.giftBps.toDouble() / StepOdds.BPS
                val view =
                    StepOddsView(
                        fromRank = PawnPromotionConfig.START_RANK + index,
                        capture = capture,
                        gift = gift,
                        advance = odds.advanceBps.toDouble() / StepOdds.BPS,
                        reach = reach,
                    )

                expectedGifts += reach * gift
                reach *= 1.0 - capture

                view
            }
        val promotion = reach
        val tiers =
            PrizeTier.PIECES
                .filter { (config.promotionWeights[it] ?: 0) > 0 }
                .map { tier ->
                    val prize = prizes.firstOrNull { it.tier == tier }

                    TierOddsView(
                        tier = tier,
                        kind = prize?.kind ?: PrizeKind.TROPHY,
                        amountUsd = prize?.takeIf { it.kind == PrizeKind.CASH }?.amountUsd,
                        fallbackCredits = prize?.fallbackCredits,
                        probability = promotion * (config.promotionWeights[tier] ?: 0) / config.totalWeight,
                    )
                }
        val gift = prizes.firstOrNull { it.tier == PrizeTier.GIFT }?.takeIf { it.kind == PrizeKind.CASH }?.amountUsd
        val expectedCash =
            tiers.sumOf { (it.amountUsd?.toDouble() ?: 0.0) * it.probability } + expectedGifts * (gift?.toDouble() ?: 0.0)

        return OddsView(
            steps = steps,
            promotion = promotion,
            tiers = tiers,
            expectedGifts = expectedGifts,
            expectedCashUsd = BigDecimal(expectedCash).setScale(EXPECTED_SCALE, RoundingMode.HALF_UP),
        )
    }

    /** A fraction of a cent per attempt is still worth publishing. */
    private const val EXPECTED_SCALE = 4
}
