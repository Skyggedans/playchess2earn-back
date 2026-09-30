package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.analysis.GameMoveAnalysis
import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.scalachesswrapper.LichessGame
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Turns a round's move rows and its engine analysis into per-ply features.
 *
 * The board is replayed once so each ply can be described by the position it was
 * played *in* — how many legal moves there were, whether the mover was in check,
 * whether the move was the only recapture. None of that survives in the stored
 * data, and all of it decides whether a ply says anything about the player.
 */
@Component
class PlyFeatureExtractor(
    private val lichessMapper: LichessMapper,
) {
    private val log = LoggerFactory.getLogger(PlyFeatureExtractor::class.java)

    /**
     * Features in ply order, or null when the round cannot be replayed.
     *
     * [moves] must be the round's moves sorted by number, and [analyses] the
     * engine's per-ply output for the same round.
     */
    fun extract(
        variant: GameVariant,
        timeLimit: GameTimeLimit,
        moves: List<GameMove>,
        analyses: List<GameMoveAnalysis>,
    ): List<PlyFeatures>? {
        if (moves.isEmpty()) return null

        val analysisByPly = analyses.associateBy { it.ply }

        return try {
            val game = LichessGame.create(lichessMapper.mapToLichessVariant(variant))

            moves.mapIndexed { index, move ->
                val ply = index + 1
                val legalMoves = game.legalMovesUci.size
                val isInCheck = game.checkSquare().isPresent
                val isCapture = game.getPieceAt(squareOf(move.toSquare)).isPresent
                val isSoleRecapture = isCapture && isSoleRecaptureOf(game, moves.getOrNull(index - 1), move)

                apply(game, move)

                featuresFor(
                    ply = ply,
                    move = move,
                    previous = moves.getOrNull(index - 1),
                    analysis = analysisByPly[ply],
                    previousAnalysis = analysisByPly[ply - 1],
                    timeLimit = timeLimit,
                    legalMoves = legalMoves,
                    isInCheck = isInCheck,
                    isCapture = isCapture,
                    isSoleRecapture = isSoleRecapture,
                )
            }
        } catch (e: Exception) {
            log.warn("Cannot replay {} round for features ({} plies): {}", variant, moves.size, e.message)

            null
        }
    }

    private fun featuresFor(
        ply: Int,
        move: GameMove,
        previous: GameMove?,
        analysis: GameMoveAnalysis?,
        previousAnalysis: GameMoveAnalysis?,
        timeLimit: GameTimeLimit,
        legalMoves: Int,
        isInCheck: Boolean,
        isCapture: Boolean,
        isSoleRecapture: Boolean,
    ): PlyFeatures {
        // The engine reports the evaluation of the position *after* each ply, so
        // the position this ply was played in is the previous ply's entry. Ply 1
        // has none — the start position is never evaluated.
        val cpBefore = previousAnalysis?.cp
        val cpAfter = analysis?.cp

        // A per-position engine timeout is written into the response as an empty
        // evaluation, which silently corrupts the neighbouring cpLoss. Neither
        // side of the difference being present is the only safe test.
        val hasEvaluation = analysis != null && (analysis.cp != null || analysis.mate != null)

        val thinkMs =
            if (ply <= 2 || previous == null) {
                // The clock does not start until both sides have moved, and there
                // is no earlier timestamp to subtract from ply 1.
                null
            } else {
                (move.time - previous.time).coerceAtLeast(0L)
            }

        val isUsable =
            ply > 1 &&
                hasEvaluation &&
                legalMoves > 1

        return PlyFeatures(
            ply = ply,
            side = move.side,
            uci = move.uci,
            bestUci = analysis?.bestMove,
            cpBefore = cpBefore,
            cpAfter = cpAfter,
            cpLoss = if (ply == 1 || !hasEvaluation) null else analysis?.cpLoss,
            legalMoves = legalMoves,
            isInCheck = isInCheck,
            isCapture = isCapture,
            isSoleRecapture = isSoleRecapture,
            thinkMs = thinkMs,
            clockRemainingMs = clockOf(move, timeLimit),
            isUsable = isUsable,
        )
    }

    /**
     * The clock the mover had left, or null when the game has none.
     *
     * For an unlimited game both columns stay at their initial value forever, so
     * reading them would invent time pressure that never existed.
     */
    private fun clockOf(
        move: GameMove,
        timeLimit: GameTimeLimit,
    ): Int? {
        if (timeLimit != GameTimeLimit.LIMITED) return null

        return when (move.side) {
            GameSide.WHITE -> move.whitePlayerTime
            GameSide.BLACK -> move.blackPlayerTime
        }
    }

    /** A capture back on the square the opponent just captured on, with no alternative. */
    private fun isSoleRecaptureOf(
        game: LichessGame,
        previous: GameMove?,
        move: GameMove,
    ): Boolean {
        if (previous == null || previous.toSquare != move.toSquare) return false

        val capturesHere =
            game.legalMovesUci.count { uci ->
                uci.length >= 4 && uci.substring(2, 4) == move.toSquare
            }

        return capturesHere == 1
    }

    private fun apply(
        game: LichessGame,
        move: GameMove,
    ) {
        val dropAt = move.uci.indexOf('@')

        if (dropAt > 0) {
            game.drop(squareOf(move.uci.substring(dropAt + 1)), move.uci[0])

            return
        }

        val promotion = move.uci.getOrNull(4)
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
}
