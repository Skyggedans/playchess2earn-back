package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.game.GameSide
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class DifficultyModelTest {
    private val properties = FairPlayProperties()
    private val model = ProxyDifficultyModel(properties)

    private val quietSeries = List(80) { 20 }

    private fun ply(
        ply: Int = 40,
        legalMoves: Int = 30,
        cpBefore: Int? = 0,
        isInCheck: Boolean = false,
        isSoleRecapture: Boolean = false,
    ) = PlyFeatures(
        ply = ply,
        side = GameSide.WHITE,
        uci = "e2e4",
        bestUci = "e2e4",
        cpBefore = cpBefore,
        cpAfter = cpBefore,
        cpLoss = 0,
        legalMoves = legalMoves,
        isInCheck = isInCheck,
        isCapture = false,
        isSoleRecapture = isSoleRecapture,
        thinkMs = 1_000,
        clockRemainingMs = 120_000,
        isUsable = true,
    )

    private fun difficulty(features: PlyFeatures) = model.difficulty(features, PlyContext(quietSeries))

    @Test
    fun `a position with one legal move is not a decision`() {
        assertThat(difficulty(ply(legalMoves = 1))).isZero()
    }

    @Test
    fun `a check with almost no replies is not a decision either`() {
        assertThat(difficulty(ply(legalMoves = 2, isInCheck = true))).isZero()
    }

    @Test
    fun `the only recapture available is not a decision`() {
        // The move a cheater takes longest over while transcribing the position —
        // and one that credits every player equally if it were scored.
        assertThat(difficulty(ply(isSoleRecapture = true))).isZero()
    }

    @Test
    fun `book plies are discounted to nothing`() {
        // Playing theory is memory, not calculation.
        assertThat(difficulty(ply(ply = 4))).isZero()
        assertThat(difficulty(ply(ply = properties.difficulty.bookPlies))).isZero()
    }

    @Test
    fun `difficulty ramps in rather than switching on`() {
        val ramping = difficulty(ply(ply = properties.difficulty.bookPlies + 2))
        val settled = difficulty(ply(ply = properties.difficulty.bookPlies + 20))

        assertThat(ramping).isGreaterThan(0.0)
        assertThat(ramping).isLessThan(settled)
    }

    @Test
    fun `a decided position forgives almost anything`() {
        val balanced = difficulty(ply(cpBefore = 0))
        val crushing = difficulty(ply(cpBefore = 2_000))

        assertThat(crushing).isLessThan(balanced)
    }

    @Test
    fun `more choices make a position harder`() {
        assertThat(difficulty(ply(legalMoves = 5)))
            .isLessThan(difficulty(ply(legalMoves = 35)))
    }

    @Test
    fun `a volatile stretch of the game is harder than a quiet one`() {
        val volatile = List(80) { index -> if (index % 2 == 0) -400 else 400 }

        assertThat(model.difficulty(ply(), PlyContext(volatile)))
            .isGreaterThan(model.difficulty(ply(), PlyContext(quietSeries)))
    }

    @Test
    fun `sharpness can be switched off without disturbing the rest`() {
        // It partly measures a 300ms search's own jitter, so zeroing it must stay
        // a legitimate configuration rather than a broken one.
        val withoutSharpness =
            ProxyDifficultyModel(
                FairPlayProperties(difficulty = DifficultyProperties(weightSharpness = 0.0)),
            )

        val volatile = List(80) { index -> if (index % 2 == 0) -400 else 400 }
        val quiet = withoutSharpness.difficulty(ply(), PlyContext(quietSeries))

        assertThat(withoutSharpness.difficulty(ply(), PlyContext(volatile))).isEqualTo(quiet)
        assertThat(quiet).isGreaterThan(0.0)
    }

    @Test
    fun `difficulty never leaves the unit interval`() {
        val extreme = ply(ply = 200, legalMoves = 400, cpBefore = 0)

        assertThat(difficulty(extreme)).isBetween(0.0, 1.0)
        assertThat(difficulty(ply(legalMoves = 2, cpBefore = 9_999))).isBetween(0.0, 1.0)
    }
}
