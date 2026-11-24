package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Random

/**
 * The per-attempt disguise of a paid puzzle (EG-817).
 *
 * The bank is the public Lichess database, so a FEN → solution table built from
 * it once solves every paid puzzle without an engine. Serving each attempt
 * mirrored and/or colour-flipped makes that table miss, and these tests pin
 * that the disguised position is still exactly the same problem.
 */
class PuzzleTransformTest {
    private val validator = PuzzleValidator()

    // Back-rank mate in one: Ra1-a8#.
    private val backRankFen = "6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1"

    // Three plies: Qd1-d8, the scripted Rf8xd8, then Re1-e8#.
    private val forcedFen = "5rk1/5ppp/8/8/8/8/8/3QR1K1 w - - 0 1"
    private val forcedSolution = listOf("d1d8", "f8d8", "e1e8")

    // Castling rights on both sides and an en-passant square to carry over.
    private val castlingFen = "r3k2r/pppq1ppp/8/3pP3/8/8/PPP2PPP/R3K2R w KQkq d6 0 12"

    // White promotes on a8 with check along the back rank.
    private val promotionFen = "2k5/P7/2K5/8/8/8/8/8 w - - 0 1"

    @Test
    fun `the identity serves the bank's own position and line`() {
        assertThat(PuzzleTransform.IDENTITY.fen(castlingFen)).isEqualTo(castlingFen)
        assertThat(PuzzleTransform.IDENTITY.uci("e7e8q")).isEqualTo("e7e8q")
    }

    @Test
    fun `a file mirror swaps a and h and moves the en-passant square with the board`() {
        val fen = "4k3/8/8/3pP3/8/8/8/R3K3 w - d6 0 30"

        assertThat(PuzzleTransform.MIRROR_FILES.fen(fen)).isEqualTo("3k4/8/8/3Pp3/8/8/8/3K3R w - e6 0 30")
        assertThat(PuzzleTransform.MIRROR_FILES.uci("a1a8")).isEqualTo("h1h8")
    }

    @Test
    fun `a colour flip swaps the colours, mirrors the ranks and hands the move to the other side`() {
        val flipped = PuzzleTransform.FLIP_COLOURS.fen(castlingFen)

        assertThat(flipped).isEqualTo("r3k2r/ppp2ppp/8/8/3Pp3/8/PPPQ1PPP/R3K2R b KQkq d3 0 12")
        assertThat(PuzzleTransform.FLIP_COLOURS.uci("e1g1")).isEqualTo("e8g8")
    }

    @Test
    fun `a colour flip of one-sided castling rights hands them to the other colour`() {
        val fen = "r3k3/8/8/8/8/8/8/4K2R w Kq - 0 1"

        assertThat(PuzzleTransform.FLIP_COLOURS.fen(fen)).isEqualTo("4k2r/8/8/8/8/8/8/R3K3 b Qk - 0 1")
    }

    @Test
    fun `both transforms together mirror the files and flip the colours`() {
        assertThat(PuzzleTransform.MIRROR_AND_FLIP.fen(backRankFen)).isEqualTo("1k5r/8/8/8/8/8/PPP5/1K6 b - - 0 1")
        assertThat(PuzzleTransform.MIRROR_AND_FLIP.uci("a1a8")).isEqualTo("h8h1")
    }

    @Test
    fun `a promotion keeps its piece through every transform`() {
        assertThat(PuzzleTransform.MIRROR_FILES.uci("a7a8q")).isEqualTo("h7h8q")
        assertThat(PuzzleTransform.FLIP_COLOURS.uci("a7a8n")).isEqualTo("a2a1n")
        assertThat(PuzzleTransform.MIRROR_AND_FLIP.uci("b7c8r")).isEqualTo("g2f1r")
    }

    @Test
    fun `every transform undoes itself, position and line alike`() {
        PuzzleTransform.entries.forEach { transform ->
            listOf(backRankFen, forcedFen, castlingFen, promotionFen).forEach { fen ->
                assertThat(transform.fen(transform.fen(fen))).`as`("%s of %s", transform, fen).isEqualTo(fen)
            }

            assertThat(transform.line(transform.line(forcedSolution))).isEqualTo(forcedSolution)
        }
    }

    @Test
    fun `a position with castling rights is never mirrored, because a mirrored king cannot castle`() {
        assertThat(PuzzleTransform.allowedFor(castlingFen))
            .containsExactlyInAnyOrder(PuzzleTransform.FLIP_COLOURS)
        assertThat(PuzzleTransform.allowedFor(backRankFen))
            .containsExactlyInAnyOrder(PuzzleTransform.MIRROR_FILES, PuzzleTransform.FLIP_COLOURS, PuzzleTransform.MIRROR_AND_FLIP)
    }

    @Test
    fun `the validator accepts the transformed solution in every transformed frame`() {
        PuzzleTransform.entries.forEach { transform ->
            val fen = transform.fen(forcedFen)
            val line = transform.line(forcedSolution)

            val first = validator.validate(fen, line, 0, line[0]) as PuzzleMoveVerdict.Correct

            assertThat(first.replyUci).`as`("%s reply", transform).isEqualTo(line[1])

            val last = validator.validate(fen, line, 2, line[2]) as PuzzleMoveVerdict.Correct

            assertThat(last.isSolved).`as`("%s solved", transform).isTrue()
        }
    }

    @Test
    fun `the validator accepts a transformed promotion`() {
        PuzzleTransform.entries.forEach { transform ->
            val fen = transform.fen(promotionFen)
            val line = transform.line(listOf("a7a8q"))

            assertThat(validator.validate(fen, line, 0, line[0])).`as`("%s", transform).isInstanceOf(PuzzleMoveVerdict.Correct::class.java)
        }
    }

    @Test
    fun `the bank's own move is wrong in a mirrored frame`() {
        val fen = PuzzleTransform.MIRROR_FILES.fen(backRankFen)
        val line = PuzzleTransform.MIRROR_FILES.line(listOf("a1a8"))

        assertThat(validator.validate(fen, line, 0, "h1h8")).isInstanceOf(PuzzleMoveVerdict.Correct::class.java)
        assertThatThrownByIllegal { validator.validate(fen, line, 0, "a1a8") }
    }

    @Test
    fun `a paid attempt is never served in the bank's own frame`() {
        val picker = PuzzleTransformPicker(Random(7))

        listOf(PuzzleMode.RUSH, PuzzleMode.DUEL, PuzzleMode.RACE, PuzzleMode.TOURNAMENT).forEach { mode ->
            repeat(200) {
                listOf(backRankFen, castlingFen, forcedFen).forEach { fen ->
                    val transform = picker.pick(mode, fen)

                    assertThat(transform).isNotEqualTo(PuzzleTransform.IDENTITY)
                    assertThat(transform.fen(fen)).isNotEqualTo(fen)
                }
            }
        }
    }

    @Test
    fun `a paid attempt draws every transform the position allows`() {
        val picker = PuzzleTransformPicker(Random(11))

        val drawn = (1..300).map { picker.pick(PuzzleMode.RUSH, backRankFen) }.toSet()

        assertThat(drawn).containsExactlyInAnyOrder(
            PuzzleTransform.MIRROR_FILES,
            PuzzleTransform.FLIP_COLOURS,
            PuzzleTransform.MIRROR_AND_FLIP,
        )
    }

    @Test
    fun `the free daily puzzle is served as it is in the bank`() {
        val picker = PuzzleTransformPicker(Random(3))

        repeat(50) {
            assertThat(picker.pick(PuzzleMode.FREE, backRankFen)).isEqualTo(PuzzleTransform.IDENTITY)
        }
    }

    private fun assertThatThrownByIllegal(call: () -> Unit) {
        org.assertj.core.api.Assertions
            .assertThatThrownBy(call)
            .hasMessageContaining("Illegal move")
    }
}
