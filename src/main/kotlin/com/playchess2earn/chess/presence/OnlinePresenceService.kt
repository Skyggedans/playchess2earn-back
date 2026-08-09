package com.playchess2earn.chess.presence

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import java.util.concurrent.TimeUnit

/**
 * Tracks which users are connected right now, derived from STOMP session
 * connect/disconnect (see WebSocketEventListener). One Redis SET per user holds
 * their live session ids, so multiple tabs count as one online user and the last
 * tab closing marks them offline. Redis (not JVM memory) so presence is shared
 * across instances behind the load balancer; a TTL is the safety net for a node
 * that dies without emitting DISCONNECT.
 */
@Service
class OnlinePresenceService(
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    /** Returns true when this was the user's first live session — they just came online. */
    fun markOnline(
        userId: Long,
        sessionId: String,
    ): Boolean {
        val key = userKey(userId)

        redisTemplate.opsForSet().add(key, sessionId)
        redisTemplate.expire(key, TTL_HOURS, TimeUnit.HOURS)

        return (redisTemplate.opsForSet().size(key) ?: 0) <= 1
    }

    /** Returns true when this was the user's last live session — they just went offline. */
    fun markOffline(
        userId: Long,
        sessionId: String,
    ): Boolean {
        // Redis auto-deletes the key once its set is empty, so a user with no
        // remaining sessions simply disappears from [onlineUserIds].
        val key = userKey(userId)

        redisTemplate.opsForSet().remove(key, sessionId)

        return (redisTemplate.opsForSet().size(key) ?: 0) == 0L
    }

    /** The ids of every currently-connected user. */
    fun onlineUserIds(): Set<Long> =
        (redisTemplate.keys("$KEY_PREFIX*") ?: emptySet())
            .mapNotNull { it.removePrefix(KEY_PREFIX).toLongOrNull() }
            .toSet()

    private fun userKey(userId: Long) = "$KEY_PREFIX$userId"

    companion object {
        private const val KEY_PREFIX = "presence:online:"
        private const val TTL_HOURS = 12L
    }
}
