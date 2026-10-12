package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.user.User
import java.time.Instant

/**
 * Who of some boards' players is connected, and when their absent creators
 * were last seen: read once, from Redis and the stamps, for every board a row,
 * a page or a frame shows (EG-511, [LobbyMapper.seatsOf]).
 */
class LobbySeats(
    private val online: Set<Long>,
    private val lastSeen: Map<Long, Instant>,
) {
    fun isOnline(user: User?): Boolean = user?.id in online

    /**
     * When [user] was last at the board, or null while they are there now.
     *
     * Published for the creator seat only. That seat already carries an
     * ungated `creatorOnline` on every public row -- it is a game they chose to
     * advertise -- and this is the same fact with a number on it, shown only
     * while they are away. Seated players are not enriched. If product ever
     * wants it gated, `UserOnlineVisibilityProvider` wraps this one call.
     */
    fun lastSeenOf(user: User): Long? {
        if (isOnline(user)) {
            return null
        }

        return lastSeen[user.id]?.toEpochMilli()
    }

    companion object {
        /** Everyone offline, never seen: a mapper built by hand, or no players at all. */
        val NOBODY = LobbySeats(emptySet(), emptyMap())
    }
}
