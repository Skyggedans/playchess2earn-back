package com.playchess2earn.chess.game.dto

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import java.math.BigDecimal


/**
 * One finished game in a user's profile history, expressed relative to that
 * user (the side they played, their opponent, the winning side and winnings).
 * [winnerSide] is null for a draw.
 */
data class GameHistoryDto(
    val id: String,
    val variant: GameVariant,
    val speed: Speed,
    val timeBase: Int,
    val timeIncrement: Int,
    val opponentNickname: String?,
    val opponentRating: Int?,
    val side: GameSide,
    val winnerSide: GameSide?,
    val ratingDelta: Int,
    val stake: BigDecimal,
    val money: BigDecimal,
    val playedAt: Long,
)
