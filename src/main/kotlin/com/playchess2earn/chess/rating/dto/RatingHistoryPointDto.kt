package com.playchess2earn.chess.rating.dto


/** One point on a category's rating-over-time chart. */
data class RatingHistoryPointDto(
    val rating: Int,
    val rd: Int,
    val createdAt: Long,
)
