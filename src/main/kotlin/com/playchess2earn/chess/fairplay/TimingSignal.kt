package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.stereotype.Component
import kotlin.math.ln

/**
 * What the timing signal found. A null [score] means "could not tell" — never a
 * zero, which would read as a positive finding of innocence.
 */
data class TimingOutcome(
    val score: Double?,
    val rho: Double?,
    val logCv: Double?,
    val inversionRate: Double?,
    val sampleSize: Int,
)

/**
 * Think time against how hard the position was.
 *
 * A human spends time roughly where the position demands it. Someone reading
 * moves off an engine does not: their pace is set by the tool, so it flattens,
 * and it inverts — the long pause lands on the forced recapture, because that is
 * where the position is being transcribed into the other window, while the
 * genuinely hard move comes back instantly.
 *
 * The times themselves are the strongest thing here, because they are the one
 * number in the pipeline the client cannot touch: the server stamps every move
 * on arrival and ignores whatever the client says about timing. Any future
 * "let the client send better think times" would hand a cheater the pen.
 *
 * Only the slow speeds are scored. In bullet and blitz the clock dictates the
 * pace rather than the position, so an honest correlation there is near zero and
 * this would accuse everybody.
 */
@Component
class TimingSignal(
    private val properties: FairPlayProperties,
) {
    fun evaluate(
        plies: List<PlyFeatures>,
        difficulties: Map<Int, Double>,
        speed: Speed,
    ): TimingOutcome {
        val config = properties.timing

        if (speed !in config.speeds) return TimingOutcome(null, null, null, null, 0)

        val sample =
            plies.filter { ply ->
                ply.isUsable &&
                    ply.thinkMs != null &&
                    // Moves made in the last seconds are governed by panic, not by
                    // the position; they would swamp the correlation.
                    (ply.clockRemainingMs == null || ply.clockRemainingMs > config.panicClockMs)
            }

        if (sample.size < config.minPlies) return TimingOutcome(null, null, null, null, sample.size)

        val times = sample.map { it.thinkMs!!.coerceIn(config.thinkFloorMs, config.thinkCapMs).toDouble() }
        val hardness = sample.map { difficulties[it.ply] ?: 0.0 }

        val rho = Statistics.spearman(times, hardness)
        val logCv = Statistics.coefficientOfVariation(times.map { ln(it) })
        val inversion = inversionRate(sample, times, difficulties)

        val score = fuse(rho, logCv, inversion, config)

        return TimingOutcome(score, rho, logCv, inversion, sample.size)
    }

    /**
     * The share of the player's longest thinks that landed on obvious moves.
     *
     * The most specific part of this signal and the hardest to explain away: a
     * player who pauses longest exactly where there was nothing to think about is
     * describing a workflow, not a thought process.
     */
    private fun inversionRate(
        sample: List<PlyFeatures>,
        times: List<Double>,
        difficulties: Map<Int, Double>,
    ): Double? {
        val config = properties.timing
        val take = (sample.size * config.inversionDecile).toInt()

        if (take < 1) return null

        val longest =
            sample.indices
                .sortedByDescending { times[it] }
                .take(take)
                .map { sample[it] }

        val obvious = properties.difficulty.obviousThreshold
        val onObvious = longest.count { (difficulties[it.ply] ?: 0.0) <= obvious }

        return onObvious.toDouble() / longest.size
    }

    private fun fuse(
        rho: Double?,
        logCv: Double?,
        inversion: Double?,
        config: TimingProperties,
    ): Double? {
        // Each term maps "what an honest player looks like" to 0 and "what the
        // tool looks like" to 1; a term that could not be computed drops out and
        // the rest are re-weighted rather than being scored as clean.
        val terms =
            listOfNotNull(
                rho?.let { config.weightRho to Statistics.scale(it, config.expectedRho, config.floorRho) },
                logCv?.let { config.weightCv to Statistics.scale(it, config.expectedLogCv, 0.0) },
                inversion?.let { config.weightInversion to Statistics.clamp(it, 0.0, 1.0) },
            ).mapNotNull { (weight, value) -> value?.let { weight to it } }

        if (terms.isEmpty()) return null

        val total = terms.sumOf { it.first }

        if (total <= 0.0) return null

        return Statistics.clamp(terms.sumOf { it.first * it.second } / total, 0.0, 1.0)
    }
}
