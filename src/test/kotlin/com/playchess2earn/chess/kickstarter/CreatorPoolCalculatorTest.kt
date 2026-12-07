package com.playchess2earn.chess.kickstarter

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CreatorPoolCalculatorTest {
    private fun basis(
        influencerId: Long,
        cents: Long,
        isEligible: Boolean = true,
    ) = CreatorBasis(influencerId = influencerId, basisCents = cents, isEligible = isEligible)

    private val rules = CreatorPoolRules(poolBasisPoints = 200, payoutThresholdCents = 0)

    @Test
    fun `the pool is two percent of what the campaign actually collected`() {
        val result = CreatorPoolCalculator.calculate(collectedCents = 10_000_000, isSuccessful = true, rules = rules, bases = listOf(basis(1, 50_000)))

        assertThat(result.poolCents).isEqualTo(200_000)
    }

    @Test
    fun `a campaign that did not succeed pays nobody`() {
        val result = CreatorPoolCalculator.calculate(collectedCents = 10_000_000, isSuccessful = false, rules = rules, bases = listOf(basis(1, 50_000)))

        assertThat(result.poolCents).isZero()
        assertThat(result.shares.single().shareCents).isZero()
        assertThat(result.remainderCents).isZero()
    }

    @Test
    fun `the pool is split in proportion to attributed pledges, not equally`() {
        val result =
            CreatorPoolCalculator.calculate(
                collectedCents = 10_000_000,
                isSuccessful = true,
                rules = rules,
                bases = listOf(basis(1, 300_000), basis(2, 100_000)),
            )

        assertThat(result.shares.associate { it.influencerId to it.shareCents }).isEqualTo(mapOf(1L to 150_000L, 2L to 50_000L))
        assertThat(result.remainderCents).isZero()
    }

    @Test
    fun `one influencer takes the whole pool`() {
        val result = CreatorPoolCalculator.calculate(collectedCents = 1_234_567, isSuccessful = true, rules = rules, bases = listOf(basis(1, 1)))

        assertThat(result.poolCents).isEqualTo(24_691)
        assertThat(result.shares.single().shareCents).isEqualTo(24_691)
        assertThat(result.remainderCents).isZero()
    }

    @Test
    fun `nobody with attributed pledges leaves the whole pool undistributed`() {
        val result =
            CreatorPoolCalculator.calculate(
                collectedCents = 10_000_000,
                isSuccessful = true,
                rules = rules,
                bases = listOf(basis(1, 0), basis(2, 0)),
            )

        assertThat(result.shares).allMatch { it.shareCents == 0L }
        assertThat(result.remainderCents).isEqualTo(200_000)
    }

    @Test
    fun `shares round down and the cents left over are reported, never lost`() {
        val result =
            CreatorPoolCalculator.calculate(
                collectedCents = 50_000,
                isSuccessful = true,
                rules = rules,
                bases = listOf(basis(1, 1), basis(2, 1), basis(3, 1)),
            )

        assertThat(result.poolCents).isEqualTo(1_000)
        assertThat(result.shares.map { it.shareCents }).containsOnly(333)
        assertThat(result.remainderCents).isEqualTo(1)
        assertThat(result.shares.sumOf { it.shareCents } + result.remainderCents).isEqualTo(result.poolCents)
    }

    @Test
    fun `the pool itself rounds down to the cent`() {
        val result = CreatorPoolCalculator.calculate(collectedCents = 149, isSuccessful = true, rules = rules, bases = listOf(basis(1, 5)))

        assertThat(result.poolCents).isEqualTo(2)
    }

    @Test
    fun `an ineligible influencer neither takes a share nor dilutes the others`() {
        val result =
            CreatorPoolCalculator.calculate(
                collectedCents = 10_000_000,
                isSuccessful = true,
                rules = rules,
                bases = listOf(basis(1, 100_000), basis(2, 900_000, isEligible = false)),
            )

        assertThat(result.shares.single { it.influencerId == 1L }.shareCents).isEqualTo(200_000)
        assertThat(result.shares.single { it.influencerId == 2L }.shareCents).isZero()
    }

    @Test
    fun `a share under the payout threshold is not paid and stays in the remainder`() {
        val result =
            CreatorPoolCalculator.calculate(
                collectedCents = 10_000_000,
                isSuccessful = true,
                rules = rules.copy(payoutThresholdCents = 10_000),
                bases = listOf(basis(1, 990_000), basis(2, 10_000)),
            )

        val small = result.shares.single { it.influencerId == 2L }

        assertThat(small.shareCents).isZero()
        assertThat(small.isBelowThreshold).isTrue()
        assertThat(result.shares.single { it.influencerId == 1L }.shareCents).isEqualTo(198_000)
        assertThat(result.remainderCents).isEqualTo(2_000)
    }

    @Test
    fun `a basis is the tags' pledges less the dropped ones and, when excluded, the minimum tier`() {
        val results =
            listOf(
                TagResult(tag = "queen-yt", pledges = 10, amountCents = 100_000, droppedCents = 10_000, minTierCents = 5_000),
                TagResult(tag = "queen-tt", pledges = 4, amountCents = 40_000, droppedCents = 0, minTierCents = 2_000),
            )

        assertThat(CreatorPoolCalculator.basisOf(results, excludeMinimumTier = false)).isEqualTo(130_000)
        assertThat(CreatorPoolCalculator.basisOf(results, excludeMinimumTier = true)).isEqualTo(123_000)
    }

    @Test
    fun `a basis never goes below zero`() {
        val results = listOf(TagResult(tag = "x", pledges = 1, amountCents = 1_000, droppedCents = 5_000, minTierCents = 0))

        assertThat(CreatorPoolCalculator.basisOf(results, excludeMinimumTier = true)).isZero()
    }
}
