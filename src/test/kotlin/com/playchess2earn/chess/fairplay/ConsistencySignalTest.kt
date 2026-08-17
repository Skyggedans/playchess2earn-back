package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.game.GameSide
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConsistencySignalTest {
    private val properties = FairPlayProperties()
    private val signal = ConsistencySignal(properties)

    private val baseClockMs = 600_000

    private fun ply(
        ply: Int,
        cpLoss: Int?,
        clockRemainingMs: Int? = baseClockMs,
        isUsable: Boolean = true,
    ) = PlyFeatures(
        ply = ply,
        side = GameSide.WHITE,
        uci = "e2e4",
        bestUci = "e2e4",
        cpBefore = 0,
        cpAfter = 0,
        cpLoss = cpLoss,
        legalMoves = 30,
        isInCheck = false,
        isCapture = false,
        isSoleRecapture = false,
        thinkMs = 1_000,
        clockRemainingMs = clockRemainingMs,
        isUsable = isUsable,
    )

    /** [losses] is one entry per ply, in order. */
    private fun plies(
        losses: List<Int>,
        clocks: List<Int>? = null,
    ) = losses.indices.map {
        ply(it + 2, losses[it], clocks?.get(it) ?: baseClockMs)
    }

    @Test
    fun `a player who is equally good in every phase looks unnaturally flat`() {
        val flat = signal.evaluate(plies(List(36) { 30 }), baseClockMs)
        val human = signal.evaluate(plies(List(12) { 10 } + List(12) { 60 } + List(12) { 25 }), baseClockMs)

        assertThat(flat.phaseAcplCv!!).isLessThan(human.phaseAcplCv!!)
        assertThat(flat.score!!).isGreaterThan(human.score!!)
    }

    @Test
    fun `not degrading in time trouble is the other half of the signal`() {
        val comfortable = List(18) { 40 }
        val clocks = List(18) { baseClockMs } + List(18) { 1_000 }

        val steady = signal.evaluate(plies(comfortable + List(18) { 40 }, clocks), baseClockMs)
        val human = signal.evaluate(plies(comfortable + List(18) { 120 }, clocks), baseClockMs)

        assertThat(steady.clockDegradation!!).isLessThan(human.clockDegradation!!)
        assertThat(steady.score!!).isGreaterThan(human.score!!)
    }

    @Test
    fun `a game without a clock has no time pressure to measure`() {
        // Both clock columns sit at their starting value forever in an unlimited
        // game; reading them would invent pressure that never existed.
        val outcome = signal.evaluate(plies(List(36) { 30 }, List(36) { baseClockMs }), null)

        assertThat(outcome.clockDegradation).isNull()
    }

    @Test
    fun `a game that never got short of time says nothing about pressure`() {
        val outcome = signal.evaluate(plies(List(36) { 30 }), baseClockMs)

        assertThat(outcome.clockDegradation).isNull()
        assertThat(outcome.phaseAcplCv).isNotNull()
    }

    @Test
    fun `a game too short to have phases is admitted rather than guessed at`() {
        val outcome = signal.evaluate(plies(List(9) { 30 }), baseClockMs)

        assertThat(outcome.phaseAcplCv).isNull()
        assertThat(outcome.score).isNull()
    }

    @Test
    fun `average loss is reported even when nothing can be scored`() {
        // The moderator dossier and the baseline signal both want it regardless.
        val outcome = signal.evaluate(plies(listOf(10, 20, 30)), baseClockMs)

        assertThat(outcome.acpl).isEqualTo(20)
        assertThat(outcome.score).isNull()
    }

    @Test
    fun `plies the engine could not evaluate are left out of the average`() {
        val mixed = List(18) { ply(it + 2, 40) } + List(18) { ply(it + 20, null) }

        assertThat(signal.evaluate(mixed, baseClockMs).acpl).isEqualTo(40)
    }

    @Test
    fun `unusable plies never reach the average`() {
        val plies = List(36) { ply(it + 2, 40, isUsable = false) }

        assertThat(signal.evaluate(plies, baseClockMs).acpl).isNull()
    }

    @Test
    fun `the score always stays a probability`() {
        val outcome = signal.evaluate(plies(List(36) { 1 }), baseClockMs)

        assertThat(outcome.score!!).isBetween(0.0, 1.0)
    }
}
