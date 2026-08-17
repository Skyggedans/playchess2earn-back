package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.fairplay.Statistics
import org.springframework.stereotype.Component
import java.math.BigDecimal

/** Everything measured about one pair, before it is fused into a score. */
data class PairMetrics(
    val lowId: Long,
    val highId: Long,
    val boards: Int,
    val distinctGames: Int,
    /** Share of boards against this partner, taken from the *weaker* side. */
    val concentrationMin: Double?,
    val challengeShare: Double?,
    /** How lopsided the result is, in standard deviations from a coin flip. */
    val resultZ: Double?,
    val drawShare: Double?,
    /** The side that lost the asymmetry — the presumed dumper. */
    val presumedDumperId: Long?,
    /** How much worse the dumper played here than they play elsewhere. */
    val throwZ: Double?,
    /** The same, against a baseline restricted to the same days — separates tilt. */
    val throwZLocal: Double?,
    val acplInPair: Int?,
    val acplBaseline: Int?,
    val baselineRounds: Int,
    /** Null while `money.enforce` is off — never zero. */
    val netFlowUsd: BigDecimal?,
    val netFlowRatio: Double?,
    val linkWeight: Double?,
)

/** The fused verdict on a pair. */
data class PairOutcome(
    val risk: Double?,
    val qualifies: Boolean,
    val reason: String?,
)

/**
 * Scores a pair of accounts for win-trading.
 *
 * ## `throwZ` is the whole thing
 *
 * Friends produce every other symptom on this list. They play each other a lot,
 * they play each other by name, their score is often lopsided because one of
 * them is simply better, and they concentrate on each other. None of that is an
 * offence, and a detector built on it is a detector of friendship.
 *
 * What friends do not produce is one player whose quality collapses **only in
 * the games where the money moves**. That is why the dumper's play measured
 * against their own baseline is both the heaviest term and a hard gate:
 *
 * > `throwZ == null` ⇒ the pair is recorded and can never qualify.
 *
 * Which means the whole pair detector is dormant while `analysis.enabled` is
 * false, because without it there are no `fairplay_reports` to compare against.
 * That is the correct behaviour, not a limitation to work around.
 *
 * ## What is still missing while `money.enforce` is off
 *
 * The money term is null, and with it the coach-and-student discriminator loses
 * a leg: "money flows away from the thrower" degrades to "the thrower lost",
 * which a coach deliberately losing to build confidence also satisfies. Named
 * here because it is the residual false positive of shadow mode.
 */
@Component
class WinTradingSignal(
    private val properties: CollusionProperties,
) {
    fun score(metrics: PairMetrics): PairOutcome {
        val config = properties.pair

        if (metrics.boards < config.minBoards) {
            return PairOutcome(null, false, "only ${metrics.boards} boards")
        }

        // One marathon rematch session between friends where somebody tilted is
        // not a pattern; it is one evening.
        if (metrics.distinctGames < config.minDistinctGames) {
            return PairOutcome(null, false, "only ${metrics.distinctGames} separate game(s)")
        }

        if (metrics.throwZ == null) {
            return PairOutcome(null, false, "no play-quality baseline for the presumed dumper")
        }

        val terms =
            listOfNotNull(
                Statistics
                    .scale(metrics.throwZ, config.throwZAtZero, config.throwZAtOne)
                    ?.let { config.weightThrow to it },
                metrics.resultZ
                    ?.let { Statistics.scale(it, config.resultZAtZero, config.resultZAtOne) }
                    ?.let { config.weightAsymmetry to it },
                metrics.concentrationMin
                    ?.let { Statistics.scale(it, config.concentrationAtZero, config.concentrationAtOne) }
                    ?.let { config.weightConcentration to it },
                metrics.netFlowRatio
                    ?.let { Statistics.scale(it, config.netFlowAtZero, config.netFlowAtOne) }
                    ?.let { config.weightMoney to it },
                metrics.challengeShare
                    ?.let { Statistics.scale(it, config.challengeAtZero, config.challengeAtOne) }
                    ?.let { config.weightSelection to it },
                metrics.linkWeight?.let { config.weightLink to Statistics.clamp(it, 0.0, 1.0) },
                Statistics
                    .scale(
                        metrics.boards.toDouble(),
                        config.minBoards.toDouble(),
                        (config.minBoards * 4).toDouble(),
                    )?.let { config.weightBoards to it },
            )

        val total = terms.sumOf { it.first }

        if (total <= 0.0) return PairOutcome(null, false, "no term carries any weight")

        // Renormalised over the terms that could be computed, so a missing money
        // signal is not silently counted as innocence.
        val risk = Statistics.clamp(terms.sumOf { it.first * it.second } / total, 0.0, 1.0)

        return PairOutcome(risk, qualifies(metrics, risk, config), reasonFor(metrics, risk, config))
    }

    private fun qualifies(
        metrics: PairMetrics,
        risk: Double,
        config: PairProperties,
    ): Boolean =
        metrics.throwZ != null &&
            metrics.throwZ >= config.minThrowZ &&
            metrics.resultZ != null &&
            metrics.resultZ >= config.minResultZ &&
            metrics.concentrationMin != null &&
            metrics.concentrationMin >= config.minConcentration &&
            risk >= config.openCaseRisk

    private fun reasonFor(
        metrics: PairMetrics,
        risk: Double,
        config: PairProperties,
    ): String? =
        when {
            metrics.throwZ == null || metrics.throwZ < config.minThrowZ -> {
                "the presumed dumper played no worse here than they do elsewhere"
            }

            metrics.resultZ == null || metrics.resultZ < config.minResultZ -> {
                "the result is not lopsided enough to stand out from chance"
            }

            metrics.concentrationMin == null || metrics.concentrationMin < config.minConcentration -> {
                "neither account concentrates on the other"
            }

            risk < config.openCaseRisk -> {
                "below the threshold once every term is weighed"
            }

            else -> {
                null
            }
        }
}
