package com.playchess2earn.chess.rating.dto

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed


/** A user's current Glicko-2 standing in one (variant, speed) category. */
data class UserRatingDto(
    val variant: GameVariant,
    val speed: Speed,
    val rating: Int,
    val rd: Int,
    val volatility: Double,
    val gamesCount: Int,
    val peak: Int,
    val lowest: Int,
    val lastPlayedAt: Long?,
)
