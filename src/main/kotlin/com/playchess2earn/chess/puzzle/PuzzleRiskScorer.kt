package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.fairplay.Statistics
import org.springframework.stereotype.Component
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One settled paid attempt as the fair-play score reads it — the server's
 * own measurements first, the client's word (stopwatch drift and telemetry)
 * after.
 */
data class PuzzleRiskSample(
    val puzzleRating: Int,
    val solved: Boolean,
    /** Server-measured, from serve to the final move. */
    val elapsedMs: Long?,
    val solverMoves: Int,
    val hintUsed: Boolean,
    val clockDriftMs: Long? = null,
    val telemetryMoves: Int? = null,
    val blurCount: Int? = null,
    val hiddenMs: Long? = null,
    val unhoveredMoves: Int? = null,
    val webdriver: Boolean? = null,
)

/** Why a score is what it is — shown to a moderator, never to the player. */
enum class PuzzleRiskReason {
    /** Solves far more of its puzzles than its rating predicts. */
    SOLVE_RATE_ABOVE_RATING,

    /** Hard puzzles solved fast, at a pace that does not grow with difficulty. */
    FAST_FLAT_TIMING,

    /** The window or app lost focus before the moves, again and again. */
    FOCUS_LOSS_BEFORE_MOVES,

    /** A move arrived from a browser reporting `navigator.webdriver`. */
    AUTOMATION_FLAG,

    /** Moves made on the web without the pointer ever reaching the board. */
    MOVES_WITHOUT_POINTER,

    /** The client's stopwatch disagrees with the server's, often. */
    CLOCK_DRIFT,

    /** Too few paid attempts for the statistical signals to say anything. */
    INSUFFICIENT_SAMPLE,
}

/** A per-session reading of one player: 0..100, the reasons, and the numbers behind them. */
data class PuzzleRiskScore(
    val score: Int,
    val reasons: List<PuzzleRiskReason>,
    val attempts: Int,
    val solveZ: Double?,
    val hardMedianMsPerMove: Long?,
    val paceRho: Double?,
    val subScores: Map<String, Double?>,
)

/**
 * Scores a player's rolling window of paid puzzle attempts (EG-818).
 *
 * Four signals, each 0..1, then weighted and damped by hint use:
 *
 * - **solve rate** against the Glicko expectation, as a binomial z-score —
 *   a 1500 solving 2400s is the engine's signature, and the only signal that
 *   scales with the sample, so a short lucky run cannot impersonate it;
 * - **pace** — the median server-measured time per move on puzzles well above
 *   the player's rating, and whether it grows with difficulty at all (a human
 *   slows down; an engine does not);
 * - **telemetry** — focus lost before moves, moves with no pointer, a
 *   webdriver flag; the client's word, so weighted low;
 * - **clock drift** — the client's stopwatch against the server's.
 *
 * Weights are chosen so that a report needs the two server-side signals
 * together: solve rate alone or pace alone stays under the threshold, and so
 * do telemetry and drift at their worst. Hints damp everything — an engine
 * user has no reason to take one.
 */
@Component
class PuzzleRiskScorer(
    private val properties: PuzzleProperties,
) {
    fun score(
        playerRating: Int,
        samples: List<PuzzleRiskSample>,
    ): PuzzleRiskScore {
        val config = properties.fairPlay
        val reasons = mutableListOf<PuzzleRiskReason>()
        val decided = samples.filter { it.elapsedMs != null || !it.solved }
        val isSufficient = decided.size >= config.minAttempts

        if (!isSufficient) reasons += PuzzleRiskReason.INSUFFICIENT_SAMPLE

        val solveZ = if (isSufficient) solveZ(playerRating, decided) else null
        val sSolve = solveZ?.let { Statistics.scale(it, config.solveZFloor, config.solveZFull) }

        val clean = decided.filter { it.solved && !it.hintUsed && it.elapsedMs != null && it.solverMoves > 0 }
        val hard = clean.filter { it.puzzleRating >= playerRating + config.hardMargin }
        val hardMedian = if (isSufficient && hard.size >= config.minHardSolves) median(hard.map(::msPerMove)) else null
        val paceRho =
            if (clean.size >= config.minHardSolves) {
                Statistics.spearman(clean.map { it.puzzleRating.toDouble() }, clean.map { msPerMove(it).toDouble() })
            } else {
                null
            }
        val sTiming =
            hardMedian?.let { median ->
                val fast = Statistics.scale(median.toDouble(), config.humanMoveMs.toDouble(), config.engineMoveMs.toDouble()) ?: 0.0
                // A pace that clearly grows with difficulty is a human's, however quick.
                val flatness = if (paceRho != null && paceRho >= PACE_GROWS_RHO) HUMAN_PACE_FACTOR else 1.0

                fast * flatness
            }

        val sTelemetry = telemetry(decided, reasons)
        val sDrift = drift(decided, reasons)

        if ((sSolve ?: 0.0) >= REASON_FLOOR) reasons += PuzzleRiskReason.SOLVE_RATE_ABOVE_RATING
        if ((sTiming ?: 0.0) >= REASON_FLOOR) reasons += PuzzleRiskReason.FAST_FLAT_TIMING

        val hintRate = if (decided.isEmpty()) 0.0 else decided.count { it.hintUsed }.toDouble() / decided.size
        val damping = 1.0 - hintRate.coerceAtMost(MAX_HINT_DAMPING)
        val weighted =
            WEIGHT_SOLVE * (sSolve ?: 0.0) +
                WEIGHT_TIMING * (sTiming ?: 0.0) +
                WEIGHT_TELEMETRY * (sTelemetry ?: 0.0) +
                WEIGHT_DRIFT * (sDrift ?: 0.0)

        return PuzzleRiskScore(
            score = (100.0 * weighted * damping).roundToInt().coerceIn(0, 100),
            reasons = reasons.distinct(),
            attempts = decided.size,
            solveZ = solveZ,
            hardMedianMsPerMove = hardMedian,
            paceRho = paceRho,
            subScores =
                mapOf(
                    "solve" to sSolve,
                    "timing" to sTiming,
                    "telemetry" to sTelemetry,
                    "drift" to sDrift,
                    "hintRate" to hintRate,
                ),
        )
    }

    /** Observed solves against the Glicko expectation of each attempt, in standard deviations. */
    private fun solveZ(
        playerRating: Int,
        samples: List<PuzzleRiskSample>,
    ): Double? {
        val expected = samples.map { 1.0 / (1.0 + 10.0.pow((it.puzzleRating - playerRating) / 400.0)) }
        val variance = expected.sumOf { it * (1.0 - it) }

        if (variance <= 0.0) return null

        return (samples.count { it.solved } - expected.sum()) / sqrt(variance)
    }

    private fun telemetry(
        samples: List<PuzzleRiskSample>,
        reasons: MutableList<PuzzleRiskReason>,
    ): Double? {
        val observed = samples.filter { (it.telemetryMoves ?: 0) > 0 }

        if (observed.any { it.webdriver == true }) {
            reasons += PuzzleRiskReason.AUTOMATION_FLAG

            return 1.0
        }

        if (observed.size < properties.fairPlay.minTelemetryAttempts) return null

        val solved = observed.filter { it.solved }
        val focusLost =
            if (solved.isEmpty()) {
                0.0
            } else {
                solved.count { (it.blurCount ?: 0) > 0 || (it.hiddenMs ?: 0) > FOCUS_HIDDEN_MS }.toDouble() / solved.size
            }
        val moves = observed.sumOf { it.telemetryMoves ?: 0 }
        val unhovered = if (moves == 0) 0.0 else observed.sumOf { it.unhoveredMoves ?: 0 }.toDouble() / moves

        val sFocus = Statistics.scale(focusLost, FOCUS_SHARE_HARMLESS, FOCUS_SHARE_FULL) ?: 0.0
        val sPointer = if (unhovered >= UNHOVERED_SHARE) UNHOVERED_SCORE else 0.0

        if (sFocus >= REASON_FLOOR) reasons += PuzzleRiskReason.FOCUS_LOSS_BEFORE_MOVES
        if (sPointer > 0.0) reasons += PuzzleRiskReason.MOVES_WITHOUT_POINTER

        return maxOf(sFocus, sPointer)
    }

    private fun drift(
        samples: List<PuzzleRiskSample>,
        reasons: MutableList<PuzzleRiskReason>,
    ): Double? {
        val reported = samples.filter { it.clockDriftMs != null }

        if (reported.size < properties.fairPlay.minTelemetryAttempts) return null

        val share = reported.count { (it.clockDriftMs ?: 0) > properties.fairPlay.driftMs }.toDouble() / reported.size
        val score = Statistics.scale(share, 0.0, DRIFT_SHARE_FULL) ?: 0.0

        if (score >= REASON_FLOOR) reasons += PuzzleRiskReason.CLOCK_DRIFT

        return score
    }

    private fun msPerMove(sample: PuzzleRiskSample): Long = (sample.elapsedMs ?: 0L) / sample.solverMoves.coerceAtLeast(1)

    private fun median(values: List<Long>): Long? {
        if (values.isEmpty()) return null

        val sorted = values.sorted()
        val middle = sorted.size / 2

        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
    }

    private companion object {
        const val WEIGHT_SOLVE = 0.45
        const val WEIGHT_TIMING = 0.35
        const val WEIGHT_TELEMETRY = 0.15
        const val WEIGHT_DRIFT = 0.05

        /** A sub-score this high is named among the reasons. */
        const val REASON_FLOOR = 0.5

        /** Hints damp the score by their rate, up to half. */
        const val MAX_HINT_DAMPING = 0.5

        /** Rank correlation of pace with difficulty that reads as a human slowing down. */
        const val PACE_GROWS_RHO = 0.3
        const val HUMAN_PACE_FACTOR = 0.5

        const val FOCUS_HIDDEN_MS = 1_000L
        const val FOCUS_SHARE_HARMLESS = 0.3
        const val FOCUS_SHARE_FULL = 0.8
        const val UNHOVERED_SHARE = 0.8
        const val UNHOVERED_SCORE = 0.6
        const val DRIFT_SHARE_FULL = 0.3
    }
}
