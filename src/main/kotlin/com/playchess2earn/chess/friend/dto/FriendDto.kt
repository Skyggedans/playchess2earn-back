package com.playchess2earn.chess.friend.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.playchess2earn.chess.friend.FriendPresence


/** One accepted friend, relative to the profile being viewed. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class FriendDto(
    val id: Long,
    val nickname: String,
    val rating: Int,
    val avatarUrl: String?,
    val presence: FriendPresence,
    val mutual: Boolean,
)
