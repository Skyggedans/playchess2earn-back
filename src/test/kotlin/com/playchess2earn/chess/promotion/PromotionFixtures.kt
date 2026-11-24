package com.playchess2earn.chess.promotion

import java.math.BigDecimal

/** A random that answers a fixed sequence, so a test decides every roll. */
class ScriptedRandom(
    vararg rolls: Int,
) : PromotionRandom {
    private val queue = ArrayDeque(rolls.toList())
    val bounds = mutableListOf<Int>()

    override fun nextInt(bound: Int): Int {
        bounds += bound
        val roll = queue.removeFirst()

        check(roll in 0 until bound) { "Scripted roll $roll is outside 0 until $bound" }

        return roll
    }

    val remaining: Int get() = queue.size
}

object PromotionFixtures {
    /** Every step: 20% captured, 10% advance with a gift, 70% advance. */
    val pawn =
        PawnPromotionConfig(
            steps = List(PawnPromotionConfig.STEPS) { StepOdds(captureBps = 2_000, giftBps = 1_000) },
            promotionWeights =
                mapOf(
                    PrizeTier.KNIGHT to 50,
                    PrizeTier.BISHOP to 25,
                    PrizeTier.ROOK to 15,
                    PrizeTier.QUEEN to 9,
                    PrizeTier.KING to 1,
                ),
        )

    val prizes =
        listOf(
            TierPrize(PrizeTier.GIFT, PrizeKind.CASH, BigDecimal("0.50")),
            TierPrize(PrizeTier.KNIGHT, PrizeKind.CASH, BigDecimal("1.00")),
            TierPrize(PrizeTier.BISHOP, PrizeKind.CASH, BigDecimal("2.00")),
            TierPrize(PrizeTier.ROOK, PrizeKind.CASH, BigDecimal("5.00")),
            TierPrize(PrizeTier.QUEEN, PrizeKind.CASH, BigDecimal("20.00"), issueCap = 10),
            TierPrize(PrizeTier.KING, PrizeKind.CASH, BigDecimal("500.00"), issueCap = 1),
        )

    /** A roll that advances with no gift at [pawn]'s odds. */
    const val ADVANCE = 5_000

    /** A roll that advances with a gift at [pawn]'s odds. */
    const val GIFT = 2_500

    /** A roll that captures at [pawn]'s odds. */
    const val CAPTURE = 100
}
