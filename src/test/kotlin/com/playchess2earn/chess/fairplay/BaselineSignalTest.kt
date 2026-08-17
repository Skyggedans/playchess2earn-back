package com.playchess2earn.chess.fairplay

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BaselineSignalTest {
    private val properties = FairPlayProperties()
    private val signal = BaselineSignal(properties)

    private fun history(
        games: Int,
        matchRate: Double = 0.35,
        acpl: Int = 55,
    ) = List(games) { BaselineSample(criticalMatchRate = matchRate, acpl = acpl) }

    @Test
    fun `playing like yourself is not a finding`() {
        val outcome =
            signal.evaluate(
                criticalMatchRate = 0.35,
                acpl = 55,
                rating = 1500,
                history = history(12),
            )

        assertThat(outcome.selfZ!!).isLessThan(1.0)
        assertThat(outcome.score!!).isLessThan(0.4)
    }

    @Test
    fun `a sudden jump away from your own history is`() {
        val outcome =
            signal.evaluate(
                criticalMatchRate = 0.85,
                acpl = 12,
                rating = 1500,
                history = history(12),
            )

        assertThat(outcome.selfZ!!).isGreaterThan(3.0)
        assertThat(outcome.score!!).isGreaterThan(0.9)
    }

    @Test
    fun `a new account has no past to deviate from`() {
        // The real limit of this signal, and exactly the account someone opens to
        // cheat for money: only the far weaker rating term is left.
        val outcome =
            signal.evaluate(
                criticalMatchRate = 0.85,
                acpl = 12,
                rating = 1500,
                history = history(properties.baseline.minGames - 1),
            )

        assertThat(outcome.selfZ).isNull()
        assertThat(outcome.ratingZ).isNotNull()
    }

    @Test
    fun `with neither a past nor a rating there is nothing to say`() {
        val outcome =
            signal.evaluate(
                criticalMatchRate = 0.85,
                acpl = 12,
                rating = null,
                history = emptyList(),
            )

        assertThat(outcome.score).isNull()
    }

    @Test
    fun `a coincidentally consistent history cannot manufacture a huge z`() {
        // Every past game identical would give a zero spread; the floor is what
        // stops an ordinary good game being divided into an accusation.
        val identical = List(12) { BaselineSample(criticalMatchRate = 0.35, acpl = 55) }

        val outcome =
            signal.evaluate(
                criticalMatchRate = 0.40,
                acpl = 50,
                rating = 1500,
                history = identical,
            )

        assertThat(outcome.selfZ!!).isLessThan(properties.baseline.zSaturation)
    }

    @Test
    fun `playing far better than the rating predicts shows in the rating term`() {
        val ordinary = signal.evaluate(null, acpl = 55, rating = 1500, history = emptyList())
        val stellar = signal.evaluate(null, acpl = 5, rating = 1500, history = emptyList())

        assertThat(stellar.ratingZ!!).isGreaterThan(ordinary.ratingZ!!)
    }

    @Test
    fun `the worse of the two readings is the one that counts`() {
        // A quiet self-history must not wash out a stark rating deviation.
        val outcome =
            signal.evaluate(
                criticalMatchRate = 0.35,
                acpl = 3,
                rating = 1500,
                history = history(12, acpl = 3),
            )

        assertThat(outcome.selfZ!!).isLessThan(outcome.ratingZ!!)
        assertThat(outcome.score!!).isGreaterThan(0.5)
    }

    @Test
    fun `the number of comparable past games is reported`() {
        val outcome = signal.evaluate(0.35, 55, 1500, history(9))

        assertThat(outcome.baselineGames).isEqualTo(9)
    }

    @Test
    fun `the score always stays a probability`() {
        val outcome = signal.evaluate(1.0, 0, 3000, history(20))

        assertThat(outcome.score!!).isBetween(0.0, 1.0)
    }
}
