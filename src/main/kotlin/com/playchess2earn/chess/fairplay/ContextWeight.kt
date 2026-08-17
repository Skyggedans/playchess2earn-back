package com.playchess2earn.chess.fairplay

import org.springframework.stereotype.Component
import java.math.BigDecimal
import kotlin.math.log10

/**
 * How much the circumstances around a game should amplify or damp its score.
 *
 * Not a signal — it never claims anything happened. It says how much weight the
 * same evidence deserves: money on the table and a stronger opponent are motive
 * and opportunity, and a recorded game is a mild discount because a moderator
 * has something to look at. Only a mild one: the camera does not see the screen
 * the overlay is drawn on.
 */
@Component
class ContextWeight(
    private val properties: FairPlayProperties,
) {
    fun weigh(
        stake: BigDecimal?,
        rating: Int?,
        opponentRating: Int?,
        isRecorded: Boolean,
    ): Double {
        val config = properties.context

        val stakeTerm = config.stakeBoost * stakeScale(stake, config)
        val opponentTerm = config.opponentBoost * opponentScale(rating, opponentRating, config)
        val recordedTerm = if (isRecorded) config.recordedDelta else 0.0

        return Statistics.clamp(
            1.0 + stakeTerm + opponentTerm + recordedTerm,
            config.minWeight,
            config.maxWeight,
        )
    }

    /** Logarithmic: the step from $1 to $10 matters more than $100 to $110. */
    private fun stakeScale(
        stake: BigDecimal?,
        config: ContextProperties,
    ): Double {
        if (stake == null || stake <= BigDecimal.ZERO) return 0.0

        val reference = log10(1.0 + config.stakeReference.coerceAtLeast(1).toDouble())

        if (reference <= 0.0) return 0.0

        return Statistics.clamp(log10(1.0 + stake.toDouble()) / reference, 0.0, 1.0)
    }

    /** Beating someone far above you is the result worth a second look. */
    private fun opponentScale(
        rating: Int?,
        opponentRating: Int?,
        config: ContextProperties,
    ): Double {
        if (rating == null || opponentRating == null) return 0.0

        val gap = (opponentRating - rating).toDouble()

        return Statistics.clamp(gap / config.opponentScaleRating.coerceAtLeast(1), 0.0, 1.0)
    }
}
