package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.promotion.PromotionFixtures.ADVANCE
import com.playchess2earn.chess.promotion.PromotionFixtures.CAPTURE
import com.playchess2earn.chess.promotion.PromotionFixtures.GIFT
import com.playchess2earn.chess.promotion.PromotionFixtures.pawn
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class PawnPromotionMechanicTest {
    @Test
    fun `a roll above capture and gift advances the pawn one rank`() {
        val draw = PawnPromotionMechanic.step(2, pawn, ScriptedRandom(ADVANCE))

        assertThat(draw.outcome).isEqualTo(PromotionStepOutcome.ADVANCE)
        assertThat(draw.rank).isEqualTo(3)
        assertThat(draw.roll).isEqualTo(ADVANCE)
        assertThat(draw.isPromoted).isFalse()
    }

    @Test
    fun `a roll inside the gift band advances with a gift`() {
        val draw = PawnPromotionMechanic.step(4, pawn, ScriptedRandom(GIFT))

        assertThat(draw.outcome).isEqualTo(PromotionStepOutcome.GIFT)
        assertThat(draw.rank).isEqualTo(5)
    }

    @Test
    fun `a roll inside the capture band takes the pawn where it stands`() {
        val draw = PawnPromotionMechanic.step(6, pawn, ScriptedRandom(CAPTURE))

        assertThat(draw.outcome).isEqualTo(PromotionStepOutcome.CAPTURED)
        assertThat(draw.rank).isEqualTo(6)
    }

    @Test
    fun `the band edges are exact - 1999 captures and 2000 is the first gift`() {
        assertThat(PawnPromotionMechanic.step(2, pawn, ScriptedRandom(1_999)).outcome).isEqualTo(PromotionStepOutcome.CAPTURED)
        assertThat(PawnPromotionMechanic.step(2, pawn, ScriptedRandom(2_000)).outcome).isEqualTo(PromotionStepOutcome.GIFT)
        assertThat(PawnPromotionMechanic.step(2, pawn, ScriptedRandom(2_999)).outcome).isEqualTo(PromotionStepOutcome.GIFT)
        assertThat(PawnPromotionMechanic.step(2, pawn, ScriptedRandom(3_000)).outcome).isEqualTo(PromotionStepOutcome.ADVANCE)
    }

    @Test
    fun `the step onto the eighth rank promotes, and a second roll picks the piece by weight`() {
        val random = ScriptedRandom(ADVANCE, 99)

        val draw = PawnPromotionMechanic.step(7, pawn, random)

        assertThat(draw.rank).isEqualTo(8)
        assertThat(draw.promotedTier).isEqualTo(PrizeTier.KING)
        assertThat(draw.pieceRoll).isEqualTo(99)
        assertThat(random.bounds).containsExactly(10_000, 100)
    }

    @Test
    fun `the piece roll walks knight, bishop, rook, queen, king in order`() {
        assertThat(PawnPromotionMechanic.pieceFor(pawn, 0)).isEqualTo(PrizeTier.KNIGHT)
        assertThat(PawnPromotionMechanic.pieceFor(pawn, 49)).isEqualTo(PrizeTier.KNIGHT)
        assertThat(PawnPromotionMechanic.pieceFor(pawn, 50)).isEqualTo(PrizeTier.BISHOP)
        assertThat(PawnPromotionMechanic.pieceFor(pawn, 75)).isEqualTo(PrizeTier.ROOK)
        assertThat(PawnPromotionMechanic.pieceFor(pawn, 90)).isEqualTo(PrizeTier.QUEEN)
        assertThat(PawnPromotionMechanic.pieceFor(pawn, 98)).isEqualTo(PrizeTier.QUEEN)
        assertThat(PawnPromotionMechanic.pieceFor(pawn, 99)).isEqualTo(PrizeTier.KING)
    }

    @Test
    fun `a gift on the last step still promotes`() {
        val draw = PawnPromotionMechanic.step(7, pawn, ScriptedRandom(GIFT, 0))

        assertThat(draw.outcome).isEqualTo(PromotionStepOutcome.GIFT)
        assertThat(draw.promotedTier).isEqualTo(PrizeTier.KNIGHT)
    }

    @Test
    fun `a captured last step draws no piece`() {
        val random = ScriptedRandom(CAPTURE)

        val draw = PawnPromotionMechanic.step(7, pawn, random)

        assertThat(draw.promotedTier).isNull()
        assertThat(random.bounds).containsExactly(10_000)
    }

    @Test
    fun `a promoted pawn takes no further step`() {
        assertThatThrownBy { PawnPromotionMechanic.step(8, pawn, ScriptedRandom(ADVANCE)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
