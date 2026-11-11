package com.playchess2earn.chess.friend.dto

/** One player the viewer has blocked — enough to draw a row and to unblock. */
data class BlockedUserDto(
    val id: Long,
    val nickname: String,
    val rating: Int,
    val avatarUrl: String?,
)
