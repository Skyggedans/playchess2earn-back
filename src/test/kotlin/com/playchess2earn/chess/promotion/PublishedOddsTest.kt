package com.playchess2earn.chess.promotion

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test

class PublishedOddsTest {
    private val close = Offset.offset(1e-9)

    @Test
    fun `the chance of promotion is the product of surviving every step`() {
        val odds = PublishedOdds.of(PromotionFixtures.pawn, PromotionFixtures.prizes)

        assertThat(odds.promotion).isCloseTo(Math.pow(0.8, 6.0), close)
        assertThat(odds.steps.map { it.fromRank }).containsExactly(2, 3, 4, 5, 6, 7)
        assertThat(odds.steps.first().reach).isEqualTo(1.0)
        assertThat(odds.steps.last().reach).isCloseTo(Math.pow(0.8, 5.0), close)
    }

    @Test
    fun `each piece's chance is promotion times its share of the weights, and the king is one in a hundred of them`() {
        val odds = PublishedOdds.of(PromotionFixtures.pawn, PromotionFixtures.prizes)
        val king = odds.tiers.single { it.tier == PrizeTier.KING }

        assertThat(king.probability).isCloseTo(Math.pow(0.8, 6.0) / 100, close)
        assertThat(odds.tiers.sumOf { it.probability }).isCloseTo(odds.promotion, close)
    }

    @Test
    fun `expected gifts and cash follow from the same config the draw reads`() {
        val odds = PublishedOdds.of(PromotionFixtures.pawn, PromotionFixtures.prizes)
        val expectedGifts = (0 until 6).sumOf { Math.pow(0.8, it.toDouble()) * 0.1 }

        assertThat(odds.expectedGifts).isCloseTo(expectedGifts, close)

        val p = Math.pow(0.8, 6.0)
        val cash = p * (0.50 * 1.00 + 0.25 * 2.00 + 0.15 * 5.00 + 0.09 * 20.00 + 0.01 * 500.00) + expectedGifts * 0.50

        assertThat(odds.expectedCashUsd.toDouble()).isCloseTo(cash, Offset.offset(0.0001))
    }

    @Test
    fun `a piece with no weight is not published at all`() {
        val config = PromotionFixtures.pawn.copy(promotionWeights = mapOf(PrizeTier.KNIGHT to 1))

        assertThat(PublishedOdds.of(config, PromotionFixtures.prizes).tiers.map { it.tier }).containsExactly(PrizeTier.KNIGHT)
    }
}
