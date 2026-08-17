package com.playchess2earn.chess.fairplay

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test

class StatisticsTest {
    @Test
    fun `too little data is admitted, not averaged over`() {
        // The whole design rests on "could not tell" being distinct from "clean".
        assertThat(Statistics.mean(emptyList())).isNull()
        assertThat(Statistics.stdev(listOf(1.0))).isNull()
        assertThat(Statistics.spearman(listOf(1.0, 2.0), listOf(1.0, 2.0))).isNull()
        assertThat(Statistics.meanDroppingHighest(listOf(1.0))).isNull()
    }

    @Test
    fun `a perfectly ordered pair correlates at one, a reversed pair at minus one`() {
        val xs = listOf(1.0, 2.0, 3.0, 4.0, 5.0)

        assertThat(Statistics.spearman(xs, xs)!!).isCloseTo(1.0, within(1e-9))
        assertThat(Statistics.spearman(xs, xs.reversed())!!).isCloseTo(-1.0, within(1e-9))
    }

    @Test
    fun `rank correlation ignores how extreme the outlier is`() {
        // Think times are heavy-tailed: one twelve-minute think would dominate a
        // Pearson correlation on its own. Only the ordering may count.
        val hardness = listOf(0.1, 0.2, 0.3, 0.4, 0.5)
        val modest = listOf(1.0, 2.0, 3.0, 4.0, 5.0)
        val extreme = listOf(1.0, 2.0, 3.0, 4.0, 500_000.0)

        assertThat(Statistics.spearman(modest, hardness))
            .isEqualTo(Statistics.spearman(extreme, hardness))
    }

    @Test
    fun `a constant series has no correlation to report`() {
        val flat = listOf(5.0, 5.0, 5.0, 5.0)

        assertThat(Statistics.spearman(flat, listOf(1.0, 2.0, 3.0, 4.0))).isNull()
    }

    @Test
    fun `a small perfect run cannot reach the z a long one does`() {
        // This is what bounds the small-sample false positive that a raw rate
        // leaves wide open: 12-for-12 is not the same claim as 48-for-48.
        val short = Statistics.binomialZ(12, 12, 0.34)!!
        val long = Statistics.binomialZ(48, 48, 0.34)!!

        assertThat(short).isLessThan(long)
    }

    @Test
    fun `performing exactly as predicted scores zero`() {
        assertThat(Statistics.binomialZ(34, 100, 0.34)!!).isCloseTo(0.0, within(1e-9))
    }

    @Test
    fun `an impossible expectation has no z`() {
        assertThat(Statistics.binomialZ(5, 10, 0.0)).isNull()
        assertThat(Statistics.binomialZ(5, 10, 1.0)).isNull()
        assertThat(Statistics.binomialZ(5, 0, 0.5)).isNull()
    }

    @Test
    fun `dropping the highest removes one brilliant game, not the pattern`() {
        assertThat(Statistics.meanDroppingHighest(listOf(0.1, 0.1, 0.1, 0.9))!!)
            .isCloseTo(0.1, within(1e-9))
        assertThat(Statistics.meanDroppingHighest(listOf(0.8, 0.8, 0.8, 0.9))!!)
            .isCloseTo(0.8, within(1e-9))
    }

    @Test
    fun `scale maps the honest end to zero and the suspicious end to one`() {
        assertThat(Statistics.scale(0.25, 0.25, -0.25)!!).isCloseTo(0.0, within(1e-9))
        assertThat(Statistics.scale(-0.25, 0.25, -0.25)!!).isCloseTo(1.0, within(1e-9))
        assertThat(Statistics.scale(0.0, 0.25, -0.25)!!).isCloseTo(0.5, within(1e-9))
    }

    @Test
    fun `scale clamps rather than extrapolating past its endpoints`() {
        assertThat(Statistics.scale(9.0, 0.25, -0.25)!!).isEqualTo(0.0)
        assertThat(Statistics.scale(-9.0, 0.25, -0.25)!!).isEqualTo(1.0)
    }

    @Test
    fun `a zero-width scale is undefined rather than infinite`() {
        assertThat(Statistics.scale(1.0, 0.5, 0.5)).isNull()
    }

    @Test
    fun `spread relative to a non-positive level means nothing`() {
        assertThat(Statistics.coefficientOfVariation(listOf(-1.0, 1.0))).isNull()
        assertThat(Statistics.coefficientOfVariation(listOf(0.0, 0.0))).isNull()
    }

    @Test
    fun `a flat series has no spread and a varied one does`() {
        assertThat(Statistics.coefficientOfVariation(listOf(10.0, 10.0, 10.0))!!)
            .isCloseTo(0.0, within(1e-9))
        assertThat(Statistics.coefficientOfVariation(listOf(5.0, 10.0, 15.0))!!)
            .isGreaterThan(0.3)
    }
}
