package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.scalachesswrapper.LichessGame
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Rebuilds a round's per-ply positions by replaying its moves.
 *
 * The engine needs one FEN per ply, and until now those could only come from
 * `position_evaluations` — rows the live evaluator writes, which exist only when
 * `analysis.enabled` was on while the game was played, and only once the last
 * ply's async evaluation has landed. Replaying the moves removes both
 * conditions: the move list is written synchronously with the game itself, so a
 * round can be analysed the moment it ends, and games played with the engine
 * switched off can be analysed after the fact.
 *
 * Deliberately uses [LichessMapper.mapToLichessVariant] ("standard") and not
 * `GameAnalysisService.mapVariant` ("chess"): the two name the same enum for two
 * different consumers — scalachess here, Fairy-Stockfish in the engine request.
 */
@Component
class FenReplay(
    private val lichessMapper: LichessMapper,
) {
    private val log = LoggerFactory.getLogger(FenReplay::class.java)

    /**
     * The FEN *after* each move, in ply order — the same positions the live
     * evaluator stores, so the engine sees identical input either way.
     *
     * Returns null when the round cannot be replayed (an unparseable move, a
     * variant whose start position this cannot reconstruct); the caller falls
     * back to the stored positions.
     */
    fun fensAfterEachPly(
        variant: GameVariant,
        moves: List<GameMove>,
    ): List<String>? {
        if (moves.isEmpty()) return null

        return try {
            val game = LichessGame.create(lichessMapper.mapToLichessVariant(variant))

            moves.map { move ->
                apply(game, move)
                game.fen
            }
        } catch (e: Exception) {
            log.warn(
                "Cannot replay {} round moves ({} plies): {}",
                variant,
                moves.size,
                e.message,
            )

            null
        }
    }

    private fun apply(
        game: LichessGame,
        move: GameMove,
    ) {
        // Crazyhouse drops are written as "P@e4". `GameMove.isDrop` is not a
        // reliable discriminator — nothing on the move path ever sets it.
        val dropAt = move.uci.indexOf(DROP_MARKER)

        if (dropAt > 0) {
            game.drop(squareOf(move.uci.substring(dropAt + 1)), move.uci[0])

            return
        }

        // A promotion is the 5th character of the uci; the move row has no column
        // of its own for it.
        val promotion = move.uci.getOrNull(PROMOTION_INDEX)
        val from = squareOf(move.fromSquare)
        val to = squareOf(move.toSquare)

        if (promotion == null) {
            game.move(from, to)
        } else {
            game.move(from, to, promotion.lowercaseChar())
        }
    }

    private fun squareOf(key: String?): Int {
        val square = key?.let { LichessGame.getSquareFromKey(it) }

        require(square != null && square.isPresent) { "Unknown square '$key'" }

        return square.asInt
    }

    private companion object {
        private const val DROP_MARKER = '@'
        private const val PROMOTION_INDEX = 4
    }
}
