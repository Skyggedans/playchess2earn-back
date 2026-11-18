package com.playchess2earn.chess.spectator

import com.fasterxml.jackson.annotation.JsonTypeName

/**
 * One authenticated viewer currently subscribed to a game's spectators topic.
 * [isPlayer] viewers are tracked for lifecycle bookkeeping but excluded from
 * the broadcast list — the two players are already shown as the opponents.
 *
 * Serialized into Redis (see SpectatorPresenceService); the logical type name
 * keeps the stored JSON compact and stable across the polymorphic redisMapper.
 */
@JsonTypeName("SpectatorPresence")
data class SpectatorPresence(
    val userId: Long,
    val nickname: String,
    val rating: Int,
    val avatarUrl: String?,
    val isPlayer: Boolean,
    /**
     * The account's verified playing title, as stored. Defaulted, so an entry
     * written to Redis before EG-775 still reads back.
     */
    val title: String? = null,
)
