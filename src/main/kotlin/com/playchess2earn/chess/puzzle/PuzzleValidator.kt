package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.scalachesswrapper.LichessGame
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component

/**
 * The outcome of checking one submitted solver move against a puzzle's stored
 * solution. Produced only by [PuzzleValidator] — the solution line itself never
 * leaves this class.
 */
sealed interface PuzzleMoveVerdict {
    /**
     * The submitted move was the solution ply. [replyUci] is the opponent's
     * scripted answer, already applied to [fen]; both are null on the final ply,
     * where [isSolved] is true instead.
     */
    data class Correct(
        val fen: String,
        val replyUci: String?,
        val isSolved: Boolean,
    ) : PuzzleMoveVerdict

    /** A legal move that is not the solution. */
    data object Wrong : PuzzleMoveVerdict
}

/**
 * Replays a puzzle from its stored FEN and decides whether a submitted move is
 * the solution. This is the only place `Puzzle.solutionUci` is read, which is
 * what keeps the solution server-side: the client is told "correct" or "wrong"
 * and is handed the position the server itself computed.
 *
 * An *illegal* move is not a wrong answer — it means the client was tampered
 * with (the board it renders proved legality before submitting), so it raises
 * 400 rather than costing the player an attempt.
 *
 * Stateless and framework-free apart from the wrapper, so it unit-tests directly.
 */
@Component
class PuzzleValidator {
    /**
     * Checks [submittedUci] as the solver's move at zero-based [ply] of
     * [solutionUci], starting from [fen] (which is already advanced past the
     * puzzle's setup move).
     */
    fun validate(
        fen: String,
        solutionUci: List<String>,
        ply: Int,
        submittedUci: String,
    ): PuzzleMoveVerdict {
        require(ply in solutionUci.indices) { "Ply $ply is outside the solution" }

        val game = replay(fen, solutionUci, ply)
        val move = parse(submittedUci)

        if (!isLegal(game, move)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Illegal move")
        }

        val expected = solutionUci[ply]

        if (!submittedUci.equals(expected, ignoreCase = true) && !isAccepted(game, fen, solutionUci, ply, move)) {
            return PuzzleMoveVerdict.Wrong
        }

        apply(game, move)

        val replyPly = ply + 1

        if (replyPly !in solutionUci.indices) {
            return PuzzleMoveVerdict.Correct(fen = game.fen, replyUci = null, isSolved = true)
        }

        val reply = solutionUci[replyPly]

        apply(game, parse(reply))

        return PuzzleMoveVerdict.Correct(fen = game.fen, replyUci = reply, isSolved = false)
    }

    /** The from-square of the solver's move at [ply] — the whole of a hint. */
    fun hintSquare(
        solutionUci: List<String>,
        ply: Int,
    ): String {
        require(ply in solutionUci.indices) { "Ply $ply is outside the solution" }

        return solutionUci[ply].take(2)
    }

    /**
     * Applies a puzzle's setup move to the raw Lichess CSV position. In the open
     * database the `FEN` column is the position *before* the opponent's setup
     * move and `Moves[0]` plays it, so what a solver should ever see is this.
     */
    fun advancePastSetup(
        csvFen: String,
        setupUci: String,
    ): String {
        val game = LichessGame.create(STANDARD, csvFen)

        apply(game, parse(setupUci))

        return game.fen
    }

    private fun replay(
        fen: String,
        solutionUci: List<String>,
        ply: Int,
    ): LichessGame {
        val game = LichessGame.create(STANDARD, fen)

        solutionUci.take(ply).forEach { apply(game, parse(it)) }

        return game
    }

    /**
     * The two standard Lichess equivalences. A puzzle line is one concrete
     * solution, but refusing every other move would fail players who found an
     * equally winning one: a mate is a mate, and a forced move cannot be wrong.
     */
    private fun isAccepted(
        game: LichessGame,
        fen: String,
        solutionUci: List<String>,
        ply: Int,
        move: UciMove,
    ): Boolean {
        if (game.legalMovesUci.size == 1) {
            return true
        }

        return deliversMate(fen, solutionUci, ply, move) &&
            deliversMate(fen, solutionUci, ply, parse(solutionUci[ply]))
    }

    private fun deliversMate(
        fen: String,
        solutionUci: List<String>,
        ply: Int,
        move: UciMove,
    ): Boolean {
        val probe = replay(fen, solutionUci, ply)

        apply(probe, move)

        return probe.isCheckMate
    }

    private fun isLegal(
        game: LichessGame,
        move: UciMove,
    ): Boolean =
        if (move.promotion == null) {
            game.isMoveLegal(move.from, move.to)
        } else {
            game.isMoveLegal(move.from, move.to, move.promotion)
        }

    private fun apply(
        game: LichessGame,
        move: UciMove,
    ) {
        if (move.promotion == null) {
            game.move(move.from, move.to)
        } else {
            game.move(move.from, move.to, move.promotion)
        }
    }

    private fun parse(uci: String): UciMove {
        if (uci.length !in 4..5) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Malformed move")
        }

        val from = square(uci.substring(0, 2))
        val to = square(uci.substring(2, 4))
        val promotion = if (uci.length == 5) uci[4].lowercaseChar() else null

        return UciMove(from, to, promotion)
    }

    private fun square(key: String): Int {
        val square = LichessGame.getSquareFromKey(key)

        if (square.isEmpty) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Malformed move")
        }

        return square.asInt
    }

    private data class UciMove(
        val from: Int,
        val to: Int,
        val promotion: Char?,
    )

    companion object {
        /**
         * Puzzles are standard chess only. The bank is imported from the Lichess
         * open database, which does not ship variant puzzles.
         */
        const val STANDARD = "standard"
    }
}
