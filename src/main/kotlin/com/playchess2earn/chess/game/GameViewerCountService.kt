package com.playchess2earn.chess.game

import org.springframework.data.redis.core.RedisOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.SessionCallback
import org.springframework.stereotype.Service

/**
 * How many people are in a room right now, guests included.
 *
 * "Room" is any place a headcount is wanted: a board (`game:{id}`) or a
 * tournament's arena chat (`tournament:{id}`). It started board-only and was
 * generalised rather than copied — the reverse lookup that makes UNSUBSCRIBE
 * work (a STOMP unsubscribe frame carries no destination, only a subscription
 * id) is the fiddly part, and a second copy of it would be a second thing to
 * get wrong.
 *
 * Deliberately a second structure alongside
 * [com.playchess2earn.chess.spectator.SpectatorPresenceService] rather than a
 * count derived from it. That one answers "who is watching" and needs a name, a
 * rating and an avatar, so it can only see signed-in viewers — which on a hub
 * whose whole point is that a guest may spectate means the number it implies is
 * wrong. This one answers "how many", stores no principal at all, and therefore
 * has nothing that could ever be rendered as a person.
 *
 * Keyed on the `(sessionId, subscriptionId)` identity and fed by the STOMP
 * lifecycle, because a subscription to the room's topic is what "I am here"
 * means: only the board page subscribes to `/topic/game/{id}/spectators`, and
 * only the tournament page subscribes to `/topic/tournament/{id}/chat`.
 *
 *  - `viewers:room:{room}`  SET of `{sessionId}:{subId}` — the count is its
 *    cardinality, and an empty set auto-deletes in Redis.
 *  - `viewers:session:{sessionId}`  SET of `{room}|{sessionId}:{subId}` so a
 *    dropped socket can clear every room it was in.
 *
 * Neither has a TTL (EG-504). One used to be the safety net for a node that died
 * without a DISCONNECT, but every join refreshed it, so a crashed node's viewers
 * inflated the count -- the reach a sponsor sees, `peakViewers` among it -- for
 * as long as anyone else kept coming. The replicas' sweep (`SessionPresence`)
 * now closes a dead replica's sessions, and every replica's own, through
 * [leaveSession], the way a DISCONNECT does.
 */
@Service
class GameViewerCountService(
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    /** Count one subscription into [room]. */
    fun join(room: String, sessionId: String?, subscriptionId: String?) {
        if (sessionId == null || subscriptionId == null) return

        val member = member(sessionId, subscriptionId)
        val roomKey = roomKey(room)
        val sessionKey = sessionKey(sessionId)

        redisTemplate.opsForSet().add(roomKey, member)
        redisTemplate.opsForSet().add(sessionKey, sessionMember(room, member))
    }

    /**
     * Drop one subscription (a tab left the board), reporting the room it was
     * in so the caller can re-announce that room's headcount.
     */
    fun leaveSubscription(sessionId: String?, subscriptionId: String?): String? {
        if (sessionId == null || subscriptionId == null) return null

        val member = member(sessionId, subscriptionId)
        val sessionKey = sessionKey(sessionId)

        // The session index says which room this subscription was in -- a
        // handful of entries at most, so a suffix match over them is fine.
        val entry = redisTemplate.opsForSet().members(sessionKey)
            .orEmpty()
            .map { it.toString() }
            .firstOrNull { it.substringAfter('|') == member }
            ?: return null

        val room = entry.substringBefore('|')

        redisTemplate.opsForSet().remove(roomKey(room), member)
        redisTemplate.opsForSet().remove(sessionKey, entry)

        return room
    }

    /** Drop every subscription a closed socket held, reporting the rooms it left. */
    fun leaveSession(sessionId: String?): List<String> {
        if (sessionId == null) return emptyList()

        val sessionKey = sessionKey(sessionId)
        val entries = redisTemplate.opsForSet().members(sessionKey).orEmpty().map { it.toString() }

        if (entries.isEmpty()) return emptyList()

        val rooms =
            entries.map { entry ->
                val room = entry.substringBefore('|')

                redisTemplate.opsForSet().remove(roomKey(room), entry.substringAfter('|'))

                room
            }

        redisTemplate.delete(sessionKey)

        return rooms.distinct()
    }

    /** The game id behind a `game:` room name, or null for any other room. */
    fun gameIdOf(room: String): String? =
        if (room.startsWith(GAME_ROOM)) room.removePrefix(GAME_ROOM) else null

    /**
     * Headcounts for a batch of rooms, missing ones reported as zero.
     *
     * One round trip rather than one per game: the caller is a scheduled
     * broadcast that asks for thirty boards every five seconds, and thirty
     * sequential SCARDs would spend thirty network latencies doing it. The
     * pipeline goes through [SessionCallback] on purpose -- issuing raw
     * connection commands instead would bypass the template's key serializer
     * and read a differently-encoded key.
     */
    fun counts(rooms: List<String>): Map<String, Int> {
        if (rooms.isEmpty()) return emptyMap()

        val sizes = redisTemplate.executePipelined(
            object : SessionCallback<Any?> {
                override fun <K : Any?, V : Any?> execute(operations: RedisOperations<K, V>): Any? {
                    @Suppress("UNCHECKED_CAST")
                    val ops = operations as RedisOperations<String, Any>

                    rooms.forEach { ops.opsForSet().size(roomKey(it)) }

                    return null
                }
            },
        )

        return rooms
            .mapIndexed { index, room -> room to (sizes.getOrNull(index) as? Long ?: 0L).toInt() }
            .toMap()
    }

    /** Headcount in one room. */
    fun count(room: String): Int = (redisTemplate.opsForSet().size(roomKey(room)) ?: 0L).toInt()

    private fun member(sessionId: String, subscriptionId: String) = "$sessionId:$subscriptionId"

    private fun sessionMember(room: String, member: String) = "$room|$member"

    private fun roomKey(room: String) = "$ROOM_KEY_PREFIX$room"

    private fun sessionKey(sessionId: String) = "$SESSION_KEY_PREFIX$sessionId"

    companion object {
        /**
         * The room a board's spectators are counted in.
         *
         * Deliberately not an instance method: naming a room is a convention,
         * not behaviour, and on the service it could be stubbed away by a
         * collaborator's mock — which reads as "nobody is watching" rather
         * than as a broken test.
         */
        fun gameRoom(gameId: String) = "$GAME_ROOM$gameId"

        /** The room a tournament's arena chat is counted in. */
        fun tournamentRoom(tournamentId: String) = "$TOURNAMENT_ROOM$tournamentId"

        private const val ROOM_KEY_PREFIX = "viewers:room:"
        private const val SESSION_KEY_PREFIX = "viewers:session:"
        const val GAME_ROOM = "game:"
        private const val TOURNAMENT_ROOM = "tournament:"
    }
}
