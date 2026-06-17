package com.playchess2earn.chess.spectator

/**
 * One authenticated viewer currently subscribed to a game's spectators topic.
 * [isPlayer] viewers are tracked for lifecycle bookkeeping but excluded from
 * the broadcast list — the two players are already shown as the opponents.
 */
data class SpectatorPresence(
    val userId: Long,
    val nickname: String,
    val rating: Int,
    val avatarUrl: String?,
    val isPlayer: Boolean,
)
