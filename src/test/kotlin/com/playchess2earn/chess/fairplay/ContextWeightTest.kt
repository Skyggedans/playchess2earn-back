package com.playchess2earn.chess.fairplay

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class ContextWeightTest {
    private val properties = FairPlayProperties()
    private val weight = ContextWeight(properties)

    private fun weigh(
        stake: String? = null,
        rating: Int? = 1500,
        opponentRating: Int? = 1500,
        isRecorded: Boolean = false,
    ) = weight.weigh(stake?.let { BigDecimal(it) }, rating, opponentRating, isRecorded)

    @Test
    fun `a casual game between equals is left exactly as measured`() {
        assertThat(weigh()).isEqualTo(1.0)
    }

    @Test
    fun `money on the table makes the same evidence matter more`() {
        assertThat(weigh(stake = "100")).isGreaterThan(weigh(stake = "1"))
        assertThat(weigh(stake = "1")).isGreaterThan(weigh())
    }

    @Test
    fun `the stake scale is logarithmic`() {
        // The step from a dollar to ten matters more than a hundred to a hundred
        // and ten; a linear scale would let one whale dominate every threshold.
        val lowStep = weigh(stake = "10") - weigh(stake = "1")
        val highStep = weigh(stake = "110") - weigh(stake = "100")

        assertThat(lowStep).isGreaterThan(highStep)
    }

    @Test
    fun `beating someone far stronger is worth a second look`() {
        assertThat(weigh(rating = 1200, opponentRating = 2000))
            .isGreaterThan(weigh(rating = 1200, opponentRating = 1200))
    }

    @Test
    fun `beating someone weaker is not, but is not a discount either`() {
        assertThat(weigh(rating = 2000, opponentRating = 1200)).isEqualTo(1.0)
    }

    @Test
    fun `a recorded game is a mild discount, never an exoneration`() {
        val recorded = weigh(stake = "100", isRecorded = true)
        val unrecorded = weigh(stake = "100", isRecorded = false)

        // The camera does not see the screen an overlay is drawn on, so this is a
        // small nudge — it must not be able to pull a game down to nothing.
        assertThat(recorded).isLessThan(unrecorded)
        assertThat(recorded).isGreaterThan(properties.context.minWeight)
    }

    @Test
    fun `the weight cannot run away in either direction`() {
        val extreme = weigh(stake = "1000000", rating = 800, opponentRating = 3000)

        assertThat(extreme).isBetween(properties.context.minWeight, properties.context.maxWeight)
        assertThat(weigh(isRecorded = true)).isGreaterThanOrEqualTo(properties.context.minWeight)
    }

    @Test
    fun `a missing rating on either side simply does not weigh in`() {
        assertThat(weigh(rating = null, opponentRating = 2000)).isEqualTo(1.0)
        assertThat(weigh(rating = 1200, opponentRating = null)).isEqualTo(1.0)
    }

    @Test
    fun `a zero stake is treated as no stake`() {
        assertThat(weigh(stake = "0")).isEqualTo(1.0)
    }
}
