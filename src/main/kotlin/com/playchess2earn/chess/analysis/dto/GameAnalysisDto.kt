package com.playchess2earn.chess.analysis.dto

import com.playchess2earn.chess.analysis.GameMoveAnalysis
import com.playchess2earn.chess.analysis.PlayerAccuracy


/**
 * Post-game analysis as served to clients. `status` is `PENDING` while the
 * deeper engine pass is still running, `READY` once `moves`/`white`/`black`
 * are populated, or `FAILED` if analysis couldn't be produced.
 */
data class GameAnalysisDto(
    val status: String,
    val engine: String? = null,
    val depth: Int? = null,
    val moveTimeMs: Int? = null,
    val moves: List<GameMoveAnalysis> = emptyList(),
    val white: PlayerAccuracy? = null,
    val black: PlayerAccuracy? = null,
)
