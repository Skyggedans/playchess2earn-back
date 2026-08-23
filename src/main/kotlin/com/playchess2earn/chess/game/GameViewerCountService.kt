package com.playchess2earn.chess.game

import org.springframework.data.redis.core.RedisOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.SessionCallback
import org.springframework.stereotype.Service
import java.util.concurrent.TimeUnit

/**
 * How many people are watching each board right now, guests included.
 *
 * Deliberately a second structure alongside
 * [com.playchess2earn.chess.spectator.SpectatorPresenceService] rather than a
 * count derived from it. That one answers "who is watching" and needs a name, a
 * rating and an avatar, so it can only see signed-in viewers — which on a hub
 * whose whole point is that a guest may spectate means the number it implies is
 * wrong. This one answers "how many", stores no principal at all, and therefore
 * has nothing that could ever be rendered as a person.
 *
 * Keyed on the same `(sessionId, subscriptionId)` identity and fed by the same
 * STOMP lifecycle, because a subscription to `/topic/game/{id}/spectators` is
 * what "I am on this board" means: only the game page subscribes to it, never
 * the hub grid.
 *
 *  - `viewers:game:{gameId}`  SET of `{sessionId}:{subId}` — the count is its
 *    cardinality, and an empty set auto-deletes in Redis.
 *  - `viewers:session:{sessionId}`  SET of `{gameId}|{sessionId}:{subId}` so a
 *    dropped socket can clear every board it was watching.
 *
 * Both carry a TTL refreshed on join, so viewers left behind by a node that
 * died without a DISCONNECT evaporate instead of inflating the count forever.
 */
@Service
class GameViewerCountService(
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    /** Count one subscription onto [gameId]. */
    fun join(gameId: String, sessionId: String?, subscriptionId: String?) {
        if (sessionId == null || subscriptionId == null) return

        val member = member(sessionId, subscriptionId)
        val gameKey = gameKey(gameId)
        val sessionKey = sessionKey(sessionId)

        redisTemplate.opsForSet().add(gameKey, member)
        redisTemplate.opsForSet().add(sessionKey, sessionMember(gameId, member))

        redisTemplate.expire(gameKey, TTL_HOURS, TimeUnit.HOURS)
        redisTemplate.expire(sessionKey, TTL_HOURS, TimeUnit.HOURS)
    }

    /** Drop one subscription (a tab left the board). */
    fun leaveSubscription(sessionId: String?, subscriptionId: String?) {
        if (sessionId == null || subscriptionId == null) return

        val member = member(sessionId, subscriptionId)
        val sessionKey = sessionKey(sessionId)

        // The session index says which board this subscription was on -- a
        // handful of entries at most, so a suffix match over them is fine.
        val entry = redisTemplate.opsForSet().members(sessionKey)
            .orEmpty()
            .map { it.toString() }
            .firstOrNull { it.substringAfter('|') == member }
            ?: return

        redisTemplate.opsForSet().remove(gameKey(entry.substringBefore('|')), member)
        redisTemplate.opsForSet().remove(sessionKey, entry)
    }

    /** Drop every subscription a closed socket held. */
    fun leaveSession(sessionId: String?) {
        if (sessionId == null) return

        val sessionKey = sessionKey(sessionId)
        val entries = redisTemplate.opsForSet().members(sessionKey).orEmpty().map { it.toString() }

        if (entries.isEmpty()) return

        entries.forEach { entry ->
            redisTemplate.opsForSet().remove(
                gameKey(entry.substringBefore('|')),
                entry.substringAfter('|'),
            )
        }

        redisTemplate.delete(sessionKey)
    }

    /**
     * Viewer counts for a batch of boards, missing ones reported as zero.
     *
     * One round trip rather than one per game: the caller is a scheduled
     * broadcast that asks for thirty boards every five seconds, and thirty
     * sequential SCARDs would spend thirty network latencies doing it. The
     * pipeline goes through [SessionCallback] on purpose -- issuing raw
     * connection commands instead would bypass the template's key serializer
     * and read a differently-encoded key.
     */
    fun counts(gameIds: List<String>): Map<String, Int> {
        if (gameIds.isEmpty()) return emptyMap()

        val sizes = redisTemplate.executePipelined(
            object : SessionCallback<Any?> {
                override fun <K : Any?, V : Any?> execute(operations: RedisOperations<K, V>): Any? {
                    @Suppress("UNCHECKED_CAST")
                    val ops = operations as RedisOperations<String, Any>

                    gameIds.forEach { ops.opsForSet().size(gameKey(it)) }

                    return null
                }
            },
        )

        return gameIds
            .mapIndexed { index, gameId -> gameId to (sizes.getOrNull(index) as? Long ?: 0L).toInt() }
            .toMap()
    }

    /** Viewers on one board. */
    fun count(gameId: String): Int = (redisTemplate.opsForSet().size(gameKey(gameId)) ?: 0L).toInt()

    private fun member(sessionId: String, subscriptionId: String) = "$sessionId:$subscriptionId"

    private fun sessionMember(gameId: String, member: String) = "$gameId|$member"

    private fun gameKey(gameId: String) = "$GAME_KEY_PREFIX$gameId"

    private fun sessionKey(sessionId: String) = "$SESSION_KEY_PREFIX$sessionId"

    companion object {
        private const val GAME_KEY_PREFIX = "viewers:game:"
        private const val SESSION_KEY_PREFIX = "viewers:session:"
        private const val TTL_HOURS = 6L
    }
}
