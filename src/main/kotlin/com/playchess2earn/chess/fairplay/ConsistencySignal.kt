package com.playchess2earn.chess.fairplay

import org.springframework.stereotype.Component

data class ConsistencyOutcome(
    val score: Double?,
    val phaseAcplCv: Double?,
    val clockDegradation: Double?,
    val acpl: Int?,
)

/**
 * Whether the player's quality moved the way a human's does.
 *
 * People are uneven. They tire, they drift in the middlegame, and they get
 * measurably worse as the clock runs out. A player whose quality is the same in
 * the opening, the middlegame and the endgame — and just as good with eight
 * seconds left as with eight minutes — is describing a tool's output, because
 * the tool does not feel time pressure.
 *
 * The weakest of the four signals and weighted accordingly: at ordinary game
 * lengths there are few plies per phase, and a genuinely simple game is flat for
 * honest reasons. It corroborates, it never accuses.
 */
@Component
class ConsistencySignal(
    private val properties: FairPlayProperties,
) {
    fun evaluate(
        plies: List<PlyFeatures>,
        baseClockMs: Int?,
    ): ConsistencyOutcome {
        val config = properties.consistency
        val usable = plies.filter { it.isUsable && it.cpLoss != null }
        val acpl = Statistics.mean(usable.map { it.cpLoss!!.toDouble() })?.toInt()

        val phaseCv = phaseAcplCv(usable, config)
        val degradation = clockDegradation(usable, baseClockMs, config)

        // Both terms map "what a human looks like" to 0 and "what a tool looks
        // like" to 1, so both run from the expected value down to zero: an even
        // player and one who never slows down are the suspicious ends.
        val terms =
            listOfNotNull(
                phaseCv?.let { Statistics.scale(it, config.expectedPhaseAcplCv, 0.0) },
                degradation?.let { Statistics.scale(it, config.expectedDegradation, 0.0) },
            )

        val score = Statistics.mean(terms)

        return ConsistencyOutcome(score, phaseCv, degradation, acpl)
    }

    /** How much the average loss varies between the thirds of the game. */
    private fun phaseAcplCv(
        usable: List<PlyFeatures>,
        config: ConsistencyProperties,
    ): Double? {
        val third = usable.size / 3

        if (third < config.minPhasePlies) return null

        val phases =
            listOf(
                usable.subList(0, third),
                usable.subList(third, 2 * third),
                usable.subList(2 * third, usable.size),
            )

        val acplByPhase = phases.mapNotNull { phase -> Statistics.mean(phase.map { it.cpLoss!!.toDouble() }) }

        if (acplByPhase.size < 3) return null

        return Statistics.coefficientOfVariation(acplByPhase)
    }

    /**
     * How much worse the player got once the clock was short, relative to how
     * they played with time in hand.
     *
     * Null for a game without a clock, and null when either side of the
     * comparison is too thin — a game that never reached time trouble simply has
     * nothing to say here, which is not the same as saying nothing went wrong.
     */
    private fun clockDegradation(
        usable: List<PlyFeatures>,
        baseClockMs: Int?,
        config: ConsistencyProperties,
    ): Double? {
        if (baseClockMs == null || baseClockMs <= 0) return null

        val threshold = baseClockMs * config.pressureClockRatio
        val timed = usable.filter { it.clockRemainingMs != null }

        val comfortable = timed.filter { it.clockRemainingMs!! > threshold }
        val pressured = timed.filter { it.clockRemainingMs!! <= threshold }

        if (comfortable.size < config.minPressurePlies || pressured.size < config.minPressurePlies) {
            return null
        }

        val comfortAcpl = Statistics.mean(comfortable.map { it.cpLoss!!.toDouble() }) ?: return null
        val pressureAcpl = Statistics.mean(pressured.map { it.cpLoss!!.toDouble() }) ?: return null

        return (pressureAcpl - comfortAcpl) / comfortAcpl.coerceAtLeast(1.0)
    }
}
