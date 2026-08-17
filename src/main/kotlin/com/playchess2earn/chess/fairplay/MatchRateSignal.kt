package com.playchess2earn.chess.fairplay

import org.springframework.stereotype.Component

data class MatchOutcome(
    val score: Double?,
    val criticalMatchRate: Double?,
    val overallMatchRate: Double?,
    val expectedMatchRate: Double?,
    val z: Double?,
    val criticalPlies: Int,
)

/**
 * Agreement with the engine's first line, on positions that were actually hard.
 *
 * This is the load-bearing signal, and the one every serious anti-cheat is built
 * on. Two things make it usable rather than dangerous:
 *
 * It is measured only on critical plies. Forced replies, book moves and decided
 * positions are agreement anybody achieves, and including them is what lets an
 * honest strong player drift past a flat accuracy threshold.
 *
 * It is scored as a binomial z against what the player's rating predicts, not as
 * a rate. A rate treats twelve-for-twelve and forty-of-forty-eight as the same
 * claim; the z does not, which is precisely the small-sample hole in the flat
 * 92%-average rule this replaces.
 */
@Component
class MatchRateSignal(
    private val properties: FairPlayProperties,
) {
    fun evaluate(
        plies: List<PlyFeatures>,
        difficulties: Map<Int, Double>,
        rating: Int?,
    ): MatchOutcome {
        val config = properties.match
        val usable = plies.filter { it.isUsable && it.bestUci != null }
        val critical =
            usable.filter { (difficulties[it.ply] ?: 0.0) >= properties.difficulty.criticalThreshold }

        val overallRate = usable.takeIf { it.isNotEmpty() }?.let { rate(it) }

        if (critical.size < config.minCriticalPlies) {
            return MatchOutcome(null, null, overallRate, null, null, critical.size)
        }

        val matched = critical.count { isMatch(it) }
        val criticalRate = matched.toDouble() / critical.size
        val expected = expectedFor(rating, config)
        val z = Statistics.binomialZ(matched, critical.size, expected)
        val score = z?.let { Statistics.clamp(it / config.zSaturation, 0.0, 1.0) }

        return MatchOutcome(score, criticalRate, overallRate, expected, z, critical.size)
    }

    private fun rate(plies: List<PlyFeatures>): Double = plies.count { isMatch(it) }.toDouble() / plies.size

    /**
     * Played the engine's move, or one it considers no worse by a hair.
     *
     * The tolerance is what stops transpositions and genuinely equal alternatives
     * from reading as disagreement — but note it leans on `cpLoss`, which is the
     * engine's before-minus-after difference and not a loss against the best
     * move, so it is a loose second chance rather than a second opinion.
     */
    private fun isMatch(ply: PlyFeatures): Boolean {
        if (ply.uci.equals(ply.bestUci, ignoreCase = true)) return true

        val loss = ply.cpLoss ?: return false

        return loss <= properties.match.cpLossTolerance
    }

    /** What a player of this strength is expected to hit on hard positions. */
    private fun expectedFor(
        rating: Int?,
        config: MatchProperties,
    ): Double {
        val strength = rating ?: config.baseRating
        val predicted =
            config.baseCriticalMatch +
                config.matchSlopePer100 * (strength - config.baseRating) / 100.0

        return Statistics.clamp(predicted, config.matchFloor, config.matchCeiling)
    }
}
