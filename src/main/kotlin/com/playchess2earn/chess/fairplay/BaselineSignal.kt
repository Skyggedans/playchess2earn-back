package com.playchess2earn.chess.fairplay

import org.springframework.stereotype.Component
import kotlin.math.max

data class BaselineOutcome(
    val score: Double?,
    val selfZ: Double?,
    val ratingZ: Double?,
    val baselineGames: Int,
)

/** One earlier game of the player's, in the same category, at the same model version. */
data class BaselineSample(
    val criticalMatchRate: Double?,
    val acpl: Int?,
)

/**
 * How far this game sits from the player the account has been until now.
 *
 * Two independent readings, and the worse of the two is taken: distance from
 * their own history, and distance from what their rating predicts. The first is
 * far stronger — a player is their own best control group — but it needs a
 * history to exist.
 *
 * That is the honest limit of this signal, and it is not one thresholds can fix:
 * a brand-new account has no past to deviate from, and a brand-new account is
 * exactly what someone intending to cheat for money opens. Here it falls back to
 * the rating term alone, which is much weaker.
 */
@Component
class BaselineSignal(
    private val properties: FairPlayProperties,
) {
    fun evaluate(
        criticalMatchRate: Double?,
        acpl: Int?,
        rating: Int?,
        history: List<BaselineSample>,
    ): BaselineOutcome {
        val config = properties.baseline
        val selfZ = selfZ(criticalMatchRate, acpl, history, config)
        val ratingZ = ratingZ(acpl, rating, config)

        val worst = listOfNotNull(selfZ, ratingZ).maxOrNull()
        val score = worst?.let { Statistics.clamp(it / config.zSaturation, 0.0, 1.0) }

        return BaselineOutcome(score, selfZ, ratingZ, history.size)
    }

    /**
     * Distance from the player's own recent games.
     *
     * Read on both the match rate (higher is worse) and the average loss (lower
     * is worse), taking whichever is more extreme. `minSd` floors the spread so
     * that a player who happened to be very consistent across a handful of games
     * cannot have an ordinary good game turned into a huge z by a tiny divisor.
     */
    private fun selfZ(
        criticalMatchRate: Double?,
        acpl: Int?,
        history: List<BaselineSample>,
        config: BaselineProperties,
    ): Double? {
        if (history.size < config.minGames) return null

        val matchZ =
            criticalMatchRate?.let { observed ->
                zAgainst(observed * 100.0, history.mapNotNull { it.criticalMatchRate }.map { it * 100.0 }, config)
            }

        val acplZ =
            acpl?.let { observed ->
                // Lower loss is the suspicious direction, so the sign is flipped.
                zAgainst(observed.toDouble(), history.mapNotNull { it.acpl }.map { it.toDouble() }, config)
                    ?.let { -it }
            }

        return listOfNotNull(matchZ, acplZ).maxOrNull()
    }

    private fun zAgainst(
        observed: Double,
        history: List<Double>,
        config: BaselineProperties,
    ): Double? {
        if (history.size < config.minGames) return null

        val mean = Statistics.mean(history) ?: return null
        val deviation = max(Statistics.stdev(history) ?: return null, config.minSd)

        return (observed - mean) / deviation
    }

    /**
     * Distance from what the rating predicts, in units of the same spread floor.
     *
     * Deliberately crude: it exists so a first-time account is not scored as
     * perfectly clean by default, not to carry a case on its own.
     */
    private fun ratingZ(
        acpl: Int?,
        rating: Int?,
        config: BaselineProperties,
    ): Double? {
        if (acpl == null || rating == null) return null

        val expected =
            Statistics.clamp(
                config.baseAcpl + config.acplSlopePer100 * (rating - properties.match.baseRating) / 100.0,
                config.acplFloor.toDouble(),
                config.acplCeiling.toDouble(),
            )

        return (expected - acpl) / config.minSd
    }
}
