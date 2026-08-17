package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.game.GameSide

/**
 * One ply, reduced to what the signals need.
 *
 * [isUsable] is the honesty gate. Several plies in every game carry no
 * information about the player, and counting them would move everybody's score
 * in the same direction — which reads as calibration drift, not as evidence.
 */
data class PlyFeatures(
    /** 1-based, matching the engine's own numbering. */
    val ply: Int,
    val side: GameSide,
    val uci: String,
    /**
     * The engine's move in the position *before* this ply.
     *
     * Always null on ply 1: the engine never evaluates the start position, so
     * there is nothing to have agreed with.
     */
    val bestUci: String?,
    /** White-POV evaluation of the position before this ply. */
    val cpBefore: Int?,
    val cpAfter: Int?,
    /**
     * The engine's own `evalBefore - evalAfter` from the mover's point of view —
     * **not** the loss against the best move, whatever its doc comment says. A
     * zero here does not mean the best move was played.
     */
    val cpLoss: Int?,
    val legalMoves: Int,
    val isInCheck: Boolean,
    val isCapture: Boolean,
    /** A capture back on the square just captured on, and the only one available. */
    val isSoleRecapture: Boolean,
    /** Server-stamped: `move[n].time - move[n-1].time`. Null for the first two plies. */
    val thinkMs: Long?,
    /** Clock left after the move; null for games without a clock. */
    val clockRemainingMs: Int?,
    val isUsable: Boolean,
)
