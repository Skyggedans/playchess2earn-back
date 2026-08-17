package com.playchess2earn.chess.fairplay

import org.springframework.stereotype.Component
import kotlin.math.abs

/**
 * How hard a position was to play, on 0..1.
 *
 * An interface because the implementation below is a substitute for a measure
 * the engine cannot currently produce. The right definition of difficulty is
 * "how many moves were within a small margin of the best one" — a position with
 * one good move is easy to find and proves nothing; a position with one good
 * move among six plausible ones is where an engine user separates from a human.
 * That needs MultiPV, and the engine returns a single line, so a MultiPV-backed
 * model is expected to replace this one rather than extend it.
 */
interface DifficultyModel {
    /** 0..1 for the position [features] was played in, given the round's eval series. */
    fun difficulty(
        features: PlyFeatures,
        context: PlyContext,
    ): Double
}

/** The round's evaluation series, so a ply can be judged against its neighbours. */
data class PlyContext(
    /** White-POV cp after each ply, in order; null where the engine gave nothing. */
    val evalSeries: List<Int?>,
)

/**
 * Difficulty from what the current engine output actually supports.
 *
 * Two of the three components are exact and cheap: how many legal moves there
 * were, and how far the position is from being decided. The third — how much the
 * evaluation is moving around this ply — is weak, because a 300ms search jitters
 * by tens of centipawns on its own, so part of what it measures is the engine
 * rather than the position. It carries the smallest weight and can be turned off.
 *
 * Two gates sit in front of all of it. A forced or nearly-forced reply is not a
 * decision, and neither is a book move — counting either would credit every
 * player equally and dilute the signal towards noise.
 */
@Component
class ProxyDifficultyModel(
    private val properties: FairPlayProperties,
) : DifficultyModel {
    override fun difficulty(
        features: PlyFeatures,
        context: PlyContext,
    ): Double {
        val config = properties.difficulty

        if (isForced(features, config)) return 0.0

        val bookRamp =
            Statistics.clamp(
                (features.ply - config.bookPlies).toDouble() / config.bookRampPlies.coerceAtLeast(1),
                0.0,
                1.0,
            )

        if (bookRamp == 0.0) return 0.0

        val raw =
            config.weightBranching * branching(features, config) +
                config.weightBalance * balance(features, config) +
                config.weightSharpness * sharpness(features, context, config)

        val total = config.weightBranching + config.weightBalance + config.weightSharpness

        if (total <= 0.0) return 0.0

        return Statistics.clamp(bookRamp * raw / total, 0.0, 1.0)
    }

    /** A reply with no real alternative tells us nothing about who chose it. */
    private fun isForced(
        features: PlyFeatures,
        config: DifficultyProperties,
    ): Boolean =
        features.legalMoves <= 1 ||
            (features.isInCheck && features.legalMoves <= 3) ||
            features.isSoleRecapture

    private fun branching(
        features: PlyFeatures,
        config: DifficultyProperties,
    ): Double {
        val span = (config.branchingSaturation - 1).coerceAtLeast(1)

        return Statistics.clamp((features.legalMoves - 1).toDouble() / span, 0.0, 1.0)
    }

    /** A position already won or lost forgives almost any move. */
    private fun balance(
        features: PlyFeatures,
        config: DifficultyProperties,
    ): Double {
        val cp = features.cpBefore ?: return 0.5

        return 1.0 - Statistics.clamp(abs(cp).toDouble() / config.decidedCp.coerceAtLeast(1), 0.0, 1.0)
    }

    private fun sharpness(
        features: PlyFeatures,
        context: PlyContext,
        config: DifficultyProperties,
    ): Double {
        if (config.weightSharpness <= 0.0) return 0.0

        val window = config.sharpnessWindowPlies
        val from = (features.ply - 1 - window).coerceAtLeast(0)
        val to = (features.ply - 1 + window).coerceAtMost(context.evalSeries.lastIndex)

        if (to < from) return 0.0

        val values = (from..to).mapNotNull { context.evalSeries.getOrNull(it) }.map { it.toDouble() }
        val deviation = Statistics.stdev(values) ?: return 0.0

        return Statistics.clamp(deviation / config.sharpnessScaleCp.coerceAtLeast(1), 0.0, 1.0)
    }
}
