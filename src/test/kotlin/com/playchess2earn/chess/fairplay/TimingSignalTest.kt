package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.chess.Speed
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TimingSignalTest {
    private val properties = FairPlayProperties()
    private val signal = TimingSignal(properties)

    private fun ply(
        ply: Int,
        thinkMs: Long?,
        clockRemainingMs: Int? = 120_000,
        isUsable: Boolean = true,
    ) = PlyFeatures(
        ply = ply,
        side = GameSide.WHITE,
        uci = "e2e4",
        bestUci = "e2e4",
        cpBefore = 0,
        cpAfter = 0,
        cpLoss = 0,
        legalMoves = 30,
        isInCheck = false,
        isCapture = false,
        isSoleRecapture = false,
        thinkMs = thinkMs,
        clockRemainingMs = clockRemainingMs,
        isUsable = isUsable,
    )

    /** [hardness] and [times] are read in step, one entry per ply. */
    private fun evaluate(
        times: List<Long>,
        hardness: List<Double>,
        speed: Speed = Speed.RAPID,
    ): TimingOutcome {
        val plies = times.indices.map { ply(it + 3, times[it]) }
        val difficulties = plies.indices.associate { plies[it].ply to hardness[it] }

        return signal.evaluate(plies, difficulties, speed)
    }

    /** Thinks in proportion to how hard each position was. */
    private fun humanTimes(count: Int) = List(count) { 1_000L + it * 900L }

    private fun risingHardness(count: Int) = List(count) { it.toDouble() / count }

    @Test
    fun `a player who thinks where the position is hard scores low`() {
        val outcome = evaluate(humanTimes(30), risingHardness(30))

        assertThat(outcome.rho!!).isGreaterThan(0.9)
        assertThat(outcome.score!!).isLessThan(0.35)
    }

    @Test
    fun `a player whose pace ignores the position scores high`() {
        // Flat pace and no relationship to difficulty: the tool's signature.
        val outcome = evaluate(List(30) { 3_000L }, risingHardness(30))

        assertThat(outcome.score!!).isGreaterThan(0.6)
    }

    @Test
    fun `pausing longest on the obvious moves is the loudest part of the signal`() {
        // Long thinks land exactly where there was nothing to think about — the
        // position is being carried to the other screen.
        val count = 30
        val hardness = List(count) { if (it < 3) 0.0 else 0.9 }
        val times = List(count) { if (it < 3) 60_000L else 800L }

        val outcome = evaluate(times, hardness)

        assertThat(outcome.inversionRate!!).isEqualTo(1.0)
        assertThat(outcome.score!!).isGreaterThan(0.7)
    }

    @Test
    fun `bullet and blitz are not scored at all`() {
        // There the clock dictates the pace, not the position, so every honest
        // player would look like a machine.
        listOf(Speed.BULLET, Speed.BLITZ).forEach { speed ->
            val outcome = evaluate(List(30) { 400L }, risingHardness(30), speed)

            assertThat(outcome.score).describedAs("%s", speed).isNull()
        }
    }

    @Test
    fun `too few plies is admitted rather than guessed at`() {
        val outcome = evaluate(humanTimes(5), risingHardness(5))

        assertThat(outcome.score).isNull()
        assertThat(outcome.sampleSize).isLessThan(properties.timing.minPlies)
    }

    @Test
    fun `moves made in the last seconds are dropped`() {
        // Panic is not deliberation; those plies would swamp the correlation.
        val plies =
            List(30) { index ->
                ply(index + 3, thinkMs = 500, clockRemainingMs = if (index < 25) 1_000 else 120_000)
            }

        val outcome = signal.evaluate(plies, plies.associate { it.ply to 0.5 }, Speed.RAPID)

        assertThat(outcome.sampleSize).isEqualTo(5)
        assertThat(outcome.score).isNull()
    }

    @Test
    fun `unusable plies never reach the sample`() {
        val plies = List(30) { ply(it + 3, thinkMs = 1_000, isUsable = false) }

        assertThat(signal.evaluate(plies, emptyMap(), Speed.RAPID).sampleSize).isZero()
    }

    @Test
    fun `a ply with no recorded think time cannot be timed`() {
        val plies = List(30) { ply(it + 3, thinkMs = null) }

        assertThat(signal.evaluate(plies, emptyMap(), Speed.RAPID).score).isNull()
    }

    @Test
    fun `one enormous think cannot carry the correlation`() {
        // Think times are clamped, so a single twelve-minute pause moves the rank
        // ordering and nothing else.
        val modest = evaluate(humanTimes(30), risingHardness(30))
        val withOutlier =
            evaluate(humanTimes(29) + listOf(99_999_999L), risingHardness(30))

        assertThat(withOutlier.score!!).isCloseTo(
            modest.score!!,
            org.assertj.core.api.Assertions
                .within(0.2),
        )
    }

    @Test
    fun `the score always stays a probability`() {
        val outcome = evaluate(List(30) { 100L }, List(30) { 1.0 })

        assertThat(outcome.score!!).isBetween(0.0, 1.0)
    }
}
