package com.playchess2earn.chess.rating

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test


/**
 * Anchors the Glicko-2 implementation against values computed independently from
 * Glickman's formulas (τ = 0.5, single-game rating period). Tolerances are loose
 * because the reference was rounded; the invariants are the real contract.
 */
class Glicko2Test {

    @Test
    fun equalPlayersWinIsSymmetricAndShrinksRd() {
        val default = Glicko2Rating()
        val win = Glicko2.update(default, default, 1.0)
        val loss = Glicko2.update(default, default, 0.0)

        assertThat(win.rating).isCloseTo(1662.3109, within(0.05))
        assertThat(loss.rating).isCloseTo(1337.6891, within(0.05))
        assertThat(win.rating - 1500.0).isCloseTo(-(loss.rating - 1500.0), within(1e-6))
        assertThat(win.rd).isLessThan(350.0)
        assertThat(win.rd).isCloseTo(290.319, within(0.05))
        assertThat(win.volatility).isCloseTo(0.06, within(1e-4))
    }

    @Test
    fun drawBetweenEqualsLeavesRatingUnchangedButShrinksRd() {
        val default = Glicko2Rating()
        val draw = Glicko2.update(default, default, 0.5)

        assertThat(draw.rating).isCloseTo(1500.0, within(0.05))
        assertThat(draw.rd).isLessThan(350.0)
    }

    @Test
    fun beatingStrongerGainsMoreThanBeatingWeaker() {
        val player = Glicko2Rating(1500.0, 200.0, 0.06)
        val vsWeak = Glicko2.update(player, Glicko2Rating(1200.0, 200.0, 0.06), 1.0).rating - 1500.0
        val vsEqual = Glicko2.update(player, Glicko2Rating(1500.0, 200.0, 0.06), 1.0).rating - 1500.0
        val vsStrong = Glicko2.update(player, Glicko2Rating(1800.0, 200.0, 0.06), 1.0).rating - 1500.0

        assertThat(vsWeak).isLessThan(vsEqual)
        assertThat(vsEqual).isLessThan(vsStrong)
        assertThat(vsWeak).isCloseTo(32.14, within(0.1))
        assertThat(vsStrong).isCloseTo(138.10, within(0.1))
    }

    @Test
    fun lowRdPlayerMovesLess() {
        val sure = Glicko2.update(Glicko2Rating(1500.0, 50.0, 0.06), Glicko2Rating(1500.0, 350.0, 0.06), 1.0)

        assertThat(sure.rating).isCloseTo(1504.9754, within(0.05))
        assertThat(sure.rd).isLessThan(51.0)
    }

    @Test
    fun inflateRaisesRdWithInactivityAndCapsAt350() {
        val player = Glicko2Rating(1500.0, 100.0, 0.06)
        val inflated = Glicko2.inflate(player, 10.0)

        assertThat(inflated.rd).isGreaterThan(100.0)
        assertThat(inflated.rd).isCloseTo(105.29, within(0.1))
        assertThat(Glicko2.inflate(Glicko2Rating(1500.0, 349.0, 0.06), 1000.0).rd).isLessThanOrEqualTo(350.0)
        assertThat(Glicko2.inflate(player, 0.0)).isEqualTo(player)
    }

    @Test
    fun extremeMismatchStaysFinite() {
        val result = Glicko2.update(Glicko2Rating(2800.0, 40.0, 0.09), Glicko2Rating(800.0, 40.0, 0.09), 0.0)

        assertThat(result.rating).isFinite()
        assertThat(result.rd).isFinite()
        assertThat(result.volatility).isFinite()
    }
}
