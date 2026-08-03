package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.web.server.ResponseStatusException

class PuzzleValidatorTest {
    private val validator = PuzzleValidator()

    // Back-rank mate in one: Ra1-a8#. Black's king is boxed in by its own pawns.
    private val backRankFen = "6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1"
    private val backRankSolution = listOf("a1a8")

    // Three-ply line: Qd1-d8, the scripted reply Rf8xd8, then Re1-e8.
    private val forcedFen = "5rk1/5ppp/8/8/8/8/8/3QR1K1 w - - 0 1"
    private val forcedSolution = listOf("d1d8", "f8d8", "e1e8")

    @Test
    fun acceptsTheSolutionMoveAndReportsTheLineSolved() {
        val verdict = validator.validate(backRankFen, backRankSolution, 0, "a1a8")

        assertThat(verdict).isInstanceOf(PuzzleMoveVerdict.Correct::class.java)

        val correct = verdict as PuzzleMoveVerdict.Correct

        assertThat(correct.isSolved).isTrue()
        assertThat(correct.replyUci).isNull()
        assertThat(correct.fen).startsWith("R5k1/5ppp")
    }

    @Test
    fun playsTheScriptedReplyWhenThePlyIsNotTheLast() {
        val verdict = validator.validate(forcedFen, forcedSolution, 0, "d1d8")

        val correct = verdict as PuzzleMoveVerdict.Correct

        assertThat(correct.isSolved).isFalse()
        assertThat(correct.replyUci).isEqualTo("f8d8")
        // Both the solver move and the reply are already applied to the position
        // the client is handed back.
        assertThat(correct.fen).startsWith("3r2k1/5ppp")
    }

    @Test
    fun resumesTheLineFromTheGivenPly() {
        val verdict = validator.validate(forcedFen, forcedSolution, 2, "e1e8")

        assertThat((verdict as PuzzleMoveVerdict.Correct).isSolved).isTrue()
    }

    @Test
    fun rejectsALegalButWrongMoveAsAMiss() {
        assertThat(validator.validate(backRankFen, backRankSolution, 0, "g1g2"))
            .isEqualTo(PuzzleMoveVerdict.Wrong)
    }

    @Test
    fun raisesRatherThanCountingAMissWhenTheMoveIsIllegal() {
        // A tampered client: the board it renders already proved legality, so an
        // illegal submission must not cost the player an attempt.
        assertThatThrownBy { validator.validate(backRankFen, backRankSolution, 0, "a1b3") }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Illegal move")
    }

    @Test
    fun raisesOnAMalformedMove() {
        assertThatThrownBy { validator.validate(backRankFen, backRankSolution, 0, "zz99") }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Malformed move")
    }

    @Test
    fun acceptsAnAlternativeMateWhenTheExpectedMoveAlsoMates() {
        // Both rooks deliver back-rank mate; the stored line names only one.
        val twoRooks = "6k1/5ppp/8/8/8/8/8/RR5K w - - 0 1"

        assertThat(validator.validate(twoRooks, listOf("a1a8"), 0, "b1b8"))
            .isInstanceOf(PuzzleMoveVerdict.Correct::class.java)
    }

    @Test
    fun acceptsAnyMoveWhenItIsTheOnlyLegalOne() {
        // White king on h1 in check from the rook on a1's file is impossible, so
        // use a real forced position: king on h1, black queen on h3, only Kg1.
        val forced = "7k/8/8/8/8/7q/8/7K w - - 0 1"

        assertThat(validator.validate(forced, listOf("h1g1"), 0, "h1g1"))
            .isInstanceOf(PuzzleMoveVerdict.Correct::class.java)
    }

    @Test
    fun understandsAPromotionMove() {
        val promotion = "8/P5k1/8/8/8/8/6K1/8 w - - 0 1"

        val verdict = validator.validate(promotion, listOf("a7a8q"), 0, "a7a8q")

        assertThat((verdict as PuzzleMoveVerdict.Correct).isSolved).isTrue()
        assertThat(verdict.fen).startsWith("Q7/6k1")
    }

    @Test
    fun distinguishesPromotionPiecesRatherThanAcceptingAnyPromotion() {
        val promotion = "8/P5k1/8/8/8/8/6K1/8 w - - 0 1"

        assertThat(validator.validate(promotion, listOf("a7a8q"), 0, "a7a8n"))
            .isEqualTo(PuzzleMoveVerdict.Wrong)
    }

    @Test
    fun aHintIsOnlyTheFromSquare() {
        assertThat(validator.hintSquare(forcedSolution, 0)).isEqualTo("d1")
        assertThat(validator.hintSquare(forcedSolution, 2)).isEqualTo("e1")
    }

    @Test
    fun advancesTheRawCsvPositionPastTheSetupMove() {
        // The Lichess CSV FEN is the position before the opponent's setup move;
        // storing it unadvanced would show the solver the wrong side to move.
        val csvFen = "6k1/5ppp/8/8/8/8/5PPP/R5K1 b - - 0 1"

        val advanced = validator.advancePastSetup(csvFen, "g7g6")

        assertThat(advanced).startsWith("6k1/5p1p/6p1")
        assertThat(advanced).contains(" w ")
    }
}
