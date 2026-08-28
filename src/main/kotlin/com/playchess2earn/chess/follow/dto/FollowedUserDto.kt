package com.playchess2earn.chess.follow.dto


/** One person the viewer follows — enough to draw a row and link to them. */
data class FollowedUserDto(
    val userId: Long,
    val nickname: String,
    val avatarUrl: String?,
)
