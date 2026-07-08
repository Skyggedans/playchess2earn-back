package com.playchess2earn.chess.session.dto


data class SessionDto(
    val id: String,
    val deviceName: String?,
    val userAgent: String?,
    /** Epoch millis — mirrors the wire convention used by e.g. FriendRequestDto. */
    val lastActiveAt: Long,
    val isCurrent: Boolean,
)
