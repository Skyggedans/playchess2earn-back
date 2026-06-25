package com.playchess2earn.chess.friend.dto

import com.fasterxml.jackson.annotation.JsonInclude


/** An incoming friend request, from the requester's perspective. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class FriendRequestDto(
    val userId: Long,
    val nickname: String,
    val rating: Int,
    val avatarUrl: String?,
    val createdAt: Long,
)
