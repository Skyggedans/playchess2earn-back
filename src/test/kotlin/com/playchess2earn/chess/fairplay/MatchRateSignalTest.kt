package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.game.GameSide
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MatchRateSignalTest {
    private val properties = FairPlayProperties()
    private val signal = MatchRateSignal(properties)

    private val critical = properties.difficulty.criticalThreshold + 0.1
    private val easy = 0.1

    private fun ply(
        ply: Int,
        matched: Boolean,
        cpLoss: Int = 200,
        bestUci: String? = "e2e4",
        isUsable: Boolean = true,
    ) = PlyFeatures(
        ply = ply,
        side = GameSide.WHITE,
        uci = if (matched) "e2e4" else "a2a3",
        bestUci = bestUci,
        cpBefore = 0,
        cpAfter = 0,
        cpLoss = cpLoss,
        legalMoves = 30,
        isInCheck = false,
        isCapture = false,
        isSoleRecapture = false,
        thinkMs = 1_000,
        clockRemainingMs = 120_000,
        isUsable = isUsable,
    )

    private fun evaluate(
        matches: Int,
        total: Int,
        hardness: Double = critical,
        rating: Int? = 1500,
    ): MatchOutcome {
        val plies = List(total) { ply(it + 2, matched = it < matches) }

        return signal.evaluate(plies, plies.associate { it.ply to hardness }, rating)
    }

    @Test
    fun `agreeing about as often as your rating predicts is not a finding`() {
        // The expected rate at 1500 is the model's base; matching it scores zero.
        val outcome = evaluate(matches = 10, total = 30)

        assertThat(outcome.expectedMatchRate!!).isEqualTo(properties.match.baseCriticalMatch)
        assertThat(outcome.score!!).isLessThan(0.2)
    }

    @Test
    fun `agreeing on nearly every hard move is`() {
        val outcome = evaluate(matches = 28, total = 30)

        assertThat(outcome.criticalMatchRate!!).isGreaterThan(0.9)
        assertThat(outcome.score!!).isGreaterThan(0.8)
    }

    @Test
    fun `a short elevated run cannot impersonate a sustained one`() {
        // The hole in a flat average: the same rate over 12 plies and over 48 is
        // not the same claim, and the score has to say so.
        val short = evaluate(matches = 7, total = 12)
        val long = evaluate(matches = 28, total = 48)

        assertThat(short.criticalMatchRate!!)
            .isCloseTo(
                long.criticalMatchRate!!,
                org.assertj.core.api.Assertions
                    .within(1e-9),
            )
        assertThat(short.score!!).isLessThan(long.score!!)
    }

    @Test
    fun `a short perfect run is weaker evidence than a long one`() {
        // Both saturate the score, so the guarantee is checked where it lives:
        // in the z, before the clamp that caps what any one game can contribute.
        val short = evaluate(matches = 12, total = 12)
        val long = evaluate(matches = 48, total = 48)

        assertThat(short.z!!).isLessThan(long.z!!)
    }

    @Test
    fun `too few hard positions means no verdict at all`() {
        val outcome = evaluate(matches = 11, total = 11)

        assertThat(outcome.score).isNull()
        assertThat(outcome.criticalPlies).isLessThan(properties.match.minCriticalPlies)
    }

    @Test
    fun `only hard positions count towards the rate`() {
        // A game of forced recaptures and book moves is agreement anybody
        // achieves; scoring it is what lets an honest strong player drift over a
        // flat accuracy threshold.
        val plies = List(40) { ply(it + 2, matched = true) }

        val outcome = signal.evaluate(plies, plies.associate { it.ply to easy }, 1500)

        assertThat(outcome.score).isNull()
        assertThat(outcome.criticalPlies).isZero()
        assertThat(outcome.overallMatchRate!!).isEqualTo(1.0)
    }

    @Test
    fun `a stronger player is expected to agree more often`() {
        val novice = evaluate(matches = 20, total = 30, rating = 1200)
        val master = evaluate(matches = 20, total = 30, rating = 2400)

        assertThat(master.expectedMatchRate!!).isGreaterThan(novice.expectedMatchRate!!)
        assertThat(master.score!!).isLessThan(novice.score!!)
    }

    @Test
    fun `the expectation never leaves its configured band`() {
        assertThat(evaluate(matches = 20, total = 30, rating = 100).expectedMatchRate!!)
            .isEqualTo(properties.match.matchFloor)
        assertThat(evaluate(matches = 20, total = 30, rating = 4000).expectedMatchRate!!)
            .isEqualTo(properties.match.matchCeiling)
    }

    @Test
    fun `an unrated player is judged against the base rating`() {
        assertThat(evaluate(matches = 20, total = 30, rating = null).expectedMatchRate!!)
            .isEqualTo(properties.match.baseCriticalMatch)
    }

    @Test
    fun `a near-equal alternative counts as agreement`() {
        // Transpositions and genuinely equal moves must not read as disagreement.
        val plies =
            List(30) { ply(it + 2, matched = false, cpLoss = properties.match.cpLossTolerance) }

        val outcome = signal.evaluate(plies, plies.associate { it.ply to critical }, 1500)

        assertThat(outcome.criticalMatchRate!!).isEqualTo(1.0)
    }

    @Test
    fun `a ply the engine never gave a best move for is not scored`() {
        // Ply 1 always looks like this: the start position is never evaluated.
        val plies = List(30) { ply(it + 2, matched = true, bestUci = null) }

        val outcome = signal.evaluate(plies, plies.associate { it.ply to critical }, 1500)

        assertThat(outcome.criticalPlies).isZero()
        assertThat(outcome.score).isNull()
    }

    @Test
    fun `unusable plies never reach the rate`() {
        val plies = List(30) { ply(it + 2, matched = true, isUsable = false) }

        assertThat(signal.evaluate(plies, plies.associate { it.ply to critical }, 1500).criticalPlies)
            .isZero()
    }
}
