package com.playchess2earn.chess.promotion

import org.springframework.stereotype.Component
import java.security.SecureRandom

/**
 * Where every draw's randomness comes from. An interface so a test can hand
 * the mechanic a fixed sequence; production is [SecurePromotionRandom].
 */
fun interface PromotionRandom {
    /** Uniform in `0 until bound`. */
    fun nextInt(bound: Int): Int
}

/**
 * [SecureRandom], because a draw that pays money must not be predictable from
 * earlier draws — `java.util.Random`'s 48-bit state is recoverable from a
 * handful of outputs.
 */
@Component
class SecurePromotionRandom : PromotionRandom {
    private val random = SecureRandom()

    override fun nextInt(bound: Int): Int = random.nextInt(bound)
}

/** What one step drew. */
data class StepDraw(
    val roll: Int,
    val outcome: PromotionStepOutcome,
    /** The rank the pawn stands on after the step; unchanged when captured. */
    val rank: Int,
    val pieceRoll: Int? = null,
    val promotedTier: PrizeTier? = null,
) {
    val isPromoted: Boolean get() = promotedTier != null
}

/**
 * The Pawn Promotion draw, one step at a time. Pure apart from [random].
 *
 * A roll in `0 until 10 000` is compared with the step's odds: below
 * `captureBps` the pawn is taken; below `captureBps + giftBps` it advances
 * with a gift; otherwise it advances. A pawn that reaches the eighth rank is
 * promoted, and a second roll in `0 until totalWeight` picks the piece,
 * walking [PrizeTier.PIECES] in their declared order.
 */
object PawnPromotionMechanic {
    fun step(
        rank: Int,
        config: PawnPromotionConfig,
        random: PromotionRandom,
    ): StepDraw {
        require(rank in PawnPromotionConfig.START_RANK until PawnPromotionConfig.PROMOTION_RANK) { "No step from rank $rank" }

        val odds = config.steps[rank - PawnPromotionConfig.START_RANK]
        val roll = random.nextInt(StepOdds.BPS)

        if (roll < odds.captureBps) return StepDraw(roll = roll, outcome = PromotionStepOutcome.CAPTURED, rank = rank)

        val outcome = if (roll < odds.captureBps + odds.giftBps) PromotionStepOutcome.GIFT else PromotionStepOutcome.ADVANCE
        val next = rank + 1

        if (next < PawnPromotionConfig.PROMOTION_RANK) return StepDraw(roll = roll, outcome = outcome, rank = next)

        val pieceRoll = random.nextInt(config.totalWeight)

        return StepDraw(
            roll = roll,
            outcome = outcome,
            rank = next,
            pieceRoll = pieceRoll,
            promotedTier = pieceFor(config, pieceRoll),
        )
    }

    fun pieceFor(
        config: PawnPromotionConfig,
        pieceRoll: Int,
    ): PrizeTier {
        var floor = 0

        PrizeTier.PIECES.forEach { tier ->
            floor += config.promotionWeights[tier] ?: 0

            if (pieceRoll < floor) return tier
        }

        error("Piece roll $pieceRoll is outside the total weight ${config.totalWeight}")
    }
}
