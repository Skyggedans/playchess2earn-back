package com.playchess2earn.chess.presence

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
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
    private val userPresenceRepository: UserPresenceRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** Returns true when this was the user's first live session — they just came online. */
    @Transactional
    fun markOnline(
        userId: Long,
        sessionId: String,
    ): Boolean {
        val key = userKey(userId)

        redisTemplate.opsForSet().add(key, sessionId)
        redisTemplate.expire(key, TTL_HOURS, TimeUnit.HOURS)

        // Stamped on the way in as well as on the way out. A node that dies
        // without emitting DISCONNECT never stamps a departure, and the Redis
        // key then expires silently — so without this the account's last
        // sighting would be whenever it happened to disconnect cleanly last,
        // which can be days before it was actually here.
        stampLastSeen(userId)

        return (redisTemplate.opsForSet().size(key) ?: 0) <= 1
    }

    /** Returns true when this was the user's last live session — they just went offline. */
    @Transactional
    fun markOffline(
        userId: Long,
        sessionId: String,
    ): Boolean {
        // Redis auto-deletes the key once its set is empty, so a user with no
        // remaining sessions simply disappears from [onlineUserIds].
        val key = userKey(userId)

        redisTemplate.opsForSet().remove(key, sessionId)
        stampLastSeen(userId)

        return (redisTemplate.opsForSet().size(key) ?: 0) == 0L
    }

    /** Whether [userId] has a live session right now. */
    fun isOnline(userId: Long): Boolean = (redisTemplate.opsForSet().size(userKey(userId)) ?: 0) > 0L

    /**
     * When [userId] was last known to be connected, or null if never.
     *
     * Only meaningful while they are offline: for a connected account the stamp
     * is whenever their newest session opened, not "now".
     */
    fun lastSeenAt(userId: Long): Instant? = userPresenceRepository.findById(userId).orElse(null)?.lastSeenAt

    /**
     * A stamp must never cost a session its connect or disconnect handling —
     * those also start grace windows on live games.
     */
    private fun stampLastSeen(userId: Long) {
        runCatching { userPresenceRepository.stamp(userId, Instant.now(clock)) }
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
