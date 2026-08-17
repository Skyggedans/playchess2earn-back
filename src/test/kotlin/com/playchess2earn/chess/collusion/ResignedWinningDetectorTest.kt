package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The sign convention, and it is the reason this suite exists.
 *
 * `game_rounds.evaluation_cp` is **side-to-move relative** — raw UCI, written
 * through unflipped — while `game_analyses.moves_json` is White-relative. Two
 * columns, two conventions, one feature. Getting it backwards does not crash or
 * fail loudly: it flags every honest player who resigned a lost game and clears
 * every account that threw one.
 */
class ResignedWinningDetectorTest {
    private val properties = CollusionProperties()
    private val detector = ResignedWinningDetector(properties)

    private val whiteToMove = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    private val blackToMove = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR b KQkq - 0 1"

    /**
     * [conceder] is the side that gave the game up — supplied by the caller in
     * production too, because an agreed draw has no `winnerSide` to derive it
     * from and this class knows nothing about who is playing.
     */
    private fun evaluate(
        fen: String? = whiteToMove,
        cp: Int? = 500,
        mate: Int? = null,
        status: GameStatus = GameStatus.RESIGN,
        conceder: GameSide? = GameSide.WHITE,
        halfMoves: Int = 40,
        concludedBy: String? = "white_player",
        isAnalysisEnabled: Boolean = true,
    ) = detector.evaluate(
        status = status,
        fen = fen,
        evaluationCp = cp,
        evaluationMate = mate,
        conceder = conceder,
        halfMoves = halfMoves,
        concludedBy = concludedBy,
        isAnalysisEnabled = isAnalysisEnabled,
    )

    // --- the sign tests ----------------------------------------------------

    @Test
    fun `white resigns while a piece up, with white to move`() {
        // +500 is White's own view here, and White is the one giving up.
        val outcome = evaluate(fen = whiteToMove, cp = 500, conceder = GameSide.WHITE)

        assertThat(outcome.flagged).isTrue()
        assertThat(outcome.concederCp).isEqualTo(500)
    }

    @Test
    fun `white resigns a lost game, with black to move`() {
        // +500 with Black to move is BLACK's view — White is losing by 500 and
        // resigning is simply correct. Reading the raw number as White's is the
        // exact bug this test exists to catch.
        val outcome = evaluate(fen = blackToMove, cp = 500, conceder = GameSide.WHITE)

        assertThat(outcome.flagged).isFalse()
        assertThat(outcome.concederCp).isEqualTo(-500)
        assertThat(outcome.reason).isEqualTo(ResignedWinningReason.NOT_WINNING)
    }

    @Test
    fun `white resigns while a piece up, with black to move`() {
        // −500 from Black's view is +500 for White, who is the one resigning.
        val outcome = evaluate(fen = blackToMove, cp = -500, conceder = GameSide.WHITE)

        assertThat(outcome.flagged).isTrue()
        assertThat(outcome.concederCp).isEqualTo(500)
    }

    @Test
    fun `black resigns while a piece up, with white to move`() {
        // −500 from White's view is +500 for Black, who is resigning.
        val outcome = evaluate(fen = whiteToMove, cp = -500, conceder = GameSide.BLACK)

        assertThat(outcome.flagged).isTrue()
        assertThat(outcome.concederCp).isEqualTo(500)
    }

    @Test
    fun `a forced mate for the player who resigned is decisive on its own`() {
        val outcome = evaluate(fen = whiteToMove, cp = null, mate = 3, conceder = GameSide.WHITE)

        assertThat(outcome.flagged).isTrue()
        assertThat(outcome.concederMate).isEqualTo(3)
    }

    @Test
    fun `a forced mate against the player who resigned is not`() {
        val outcome = evaluate(fen = whiteToMove, cp = null, mate = -3, conceder = GameSide.WHITE)

        assertThat(outcome.flagged).isFalse()
    }

    // --- preconditions, each with its own reason ---------------------------

    @Test
    fun `a missing evaluation is admitted, never read as an equal position`() {
        val outcome = evaluate(cp = null, mate = null)

        assertThat(outcome.flagged).isFalse()
        assertThat(outcome.reason).isEqualTo(ResignedWinningReason.NO_EVAL)
        assertThat(outcome.concederCp).isNull()
    }

    @Test
    fun `without the engine the whole check is dormant`() {
        val outcome = evaluate(isAnalysisEnabled = false)

        assertThat(outcome.reason).isEqualTo(ResignedWinningReason.ANALYSIS_OFF)
    }

    @Test
    fun `an early resignation is irritation, not collusion`() {
        val outcome = evaluate(halfMoves = properties.resign.minPlies - 1)

        assertThat(outcome.reason).isEqualTo(ResignedWinningReason.TOO_SHORT)
    }

    @Test
    fun `without a FEN the side to move is unknown and nothing is claimed`() {
        assertThat(evaluate(fen = null).reason).isEqualTo(ResignedWinningReason.NO_FEN)
        assertThat(evaluate(fen = "not-a-fen").reason).isEqualTo(ResignedWinningReason.NO_FEN)
    }

    @Test
    fun `an advantage below a whole piece is not a concession worth flagging`() {
        // The live evaluation is a 150ms search; only its verdict on who is
        // better is trustworthy, so the threshold is coarse on purpose.
        val outcome = evaluate(cp = properties.resign.minWinningCp - 1)

        assertThat(outcome.flagged).isFalse()
        assertThat(outcome.reason).isEqualTo(ResignedWinningReason.NOT_WINNING)
    }

    @Test
    fun `a game that ended some other way is not a concession`() {
        listOf(GameStatus.FINISH, GameStatus.TIMEOUT, GameStatus.FORFEIT, GameStatus.CANCEL)
            .forEach { status ->
                assertThat(evaluate(status = status).reason)
                    .describedAs("status %s", status)
                    .isEqualTo(ResignedWinningReason.NOT_A_CONCESSION)
            }
    }

    // --- draws -------------------------------------------------------------

    @Test
    fun `an agreed draw from a winning position is reported and marked as a draw`() {
        val outcome =
            evaluate(
                status = GameStatus.DRAW,
                conceder = GameSide.WHITE,
                cp = 500,
                fen = whiteToMove,
                concludedBy = "white_player",
            )

        assertThat(outcome.isAgreedDraw).isTrue()
        assertThat(outcome.concludedBy).isEqualTo("white_player")
    }

    @Test
    fun `a draw nobody is recorded as proposing accuses nobody`() {
        // Every DRAW row from before `concluded_by` looks like this, and so does
        // every stalemate and threefold: the caller cannot resolve a conceding
        // side, so there is no one to name however winning the position was.
        val outcome =
            evaluate(
                status = GameStatus.DRAW,
                conceder = null,
                cp = 500,
                concludedBy = null,
            )

        assertThat(outcome.flagged).isFalse()
        assertThat(outcome.reason).isEqualTo(ResignedWinningReason.NO_CONCEDER)
    }

    @Test
    fun `a draw resolves its side from the FEN, which a null currentSide cannot`() {
        // `declareDraw` nulls `currentSide` while `resign` leaves it set, which
        // is why the side to move is only ever read from the FEN.
        val outcome =
            evaluate(
                status = GameStatus.DRAW,
                fen = blackToMove,
                cp = -500,
                conceder = GameSide.WHITE,
                concludedBy = "white_player",
            )

        assertThat(outcome.concederCp).isEqualTo(500)
        assertThat(outcome.flagged).isTrue()
    }

    @Test
    fun `the shipped thresholds are what the design says they are`() {
        assertThat(properties.resign.minWinningCp).isEqualTo(300)
        assertThat(properties.resign.minPlies).isEqualTo(12)
        assertThat(properties.modelVersion).isEqualTo(1)
    }
}
