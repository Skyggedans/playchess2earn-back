package com.playchess2earn.chess.game.dto

import com.playchess2earn.chess.game.GameHistoryResult
import com.playchess2earn.chess.shared.chess.GameVariant
import java.math.BigDecimal


/**
 * One finished game in a user's profile history, expressed relative to that
 * user (their side, their opponent, their result/winnings).
 */
data class GameHistoryDto(
    val id: String,
    val variant: GameVariant,
    val timeBase: Int,
    val timeIncrement: Int,
    val opponentNickname: String?,
    val opponentRating: Int?,
    val white: Boolean,
    val result: GameHistoryResult,
    val ratingDelta: Int,
    val stake: BigDecimal,
    val money: BigDecimal,
    val playedAt: Long,
)
