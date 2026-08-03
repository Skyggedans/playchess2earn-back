package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * The Redis-backed guards around a paid session: one at a time, not too fast,
 * and a clock the whole cluster can see.
 *
 * All three are cross-node by construction — the app runs behind a load
 * balancer, so a JVM-local counter would be no guard at all.
 */
@Component
class PuzzleGuard(
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    /**
     * Claims the caller's single live paid session.
     *
     * Without this, six browser tabs are six stakes on the same puzzle — the
     * mockup has no concept of it at all. The claim carries a TTL rather than
     * relying on release, so a crashed node cannot lock a player out forever.
     */
    fun claimActiveSession(
        userId: Long,
        sessionId: String,
    ) {
        val claimed =
            redisTemplate
                .opsForValue()
                .setIfAbsent(activeKey(userId), sessionId, ACTIVE_TTL)

        if (claimed != true) {
            throw ApiException(HttpStatus.CONFLICT, "Finish your current puzzle session first")
        }
    }

    /** Releases the claim once a session settles. */
    fun releaseActiveSession(userId: Long) {
        redisTemplate.delete(activeKey(userId))
    }

    /** The session the user is currently holding open, if any. */
    fun activeSessionOf(userId: Long): String? = redisTemplate.opsForValue().get(activeKey(userId))?.toString()

    /**
     * A token bucket over submits.
     *
     * Brute-forcing every legal move is the obvious attack on a puzzle worth
     * money. Single-strike scoring already kills it in paid modes, but free play
     * and the illegal-move path need an explicit ceiling.
     */
    fun requireSubmitAllowance(
        sessionId: String,
        userId: Long,
    ) {
        val key = "$SUBMIT_KEY_PREFIX$sessionId:$userId"
        val count = redisTemplate.opsForValue().increment(key) ?: return

        if (count == 1L) {
            redisTemplate.expire(key, SUBMIT_WINDOW)
        }

        if (count > SUBMIT_BURST) {
            throw ApiException(HttpStatus.TOO_MANY_REQUESTS, "Slow down")
        }
    }

    /**
     * Registers a session's deadline in a sorted set the sweeper scans.
     *
     * A ZSET keyed by expiry beats scanning the sessions table every second, and
     * mirrors how `game` expires its clocks.
     */
    fun scheduleDeadline(
        sessionId: String,
        deadline: Instant,
    ) {
        redisTemplate.opsForZSet().add(DEADLINES_KEY, sessionId, deadline.toEpochMilli().toDouble())
    }

    fun clearDeadline(sessionId: String) {
        redisTemplate.opsForZSet().remove(DEADLINES_KEY, sessionId)
    }

    /** Session ids whose clock has run out, oldest first. */
    fun expiredSessions(now: Instant): List<String> =
        redisTemplate
            .opsForZSet()
            .rangeByScore(DEADLINES_KEY, 0.0, now.toEpochMilli().toDouble())
            .orEmpty()
            .map { it.toString() }

    /**
     * Claims the right to expire one session.
     *
     * Deliberately never released — it TTLs out. The sweeper runs on every node
     * without a scheduler lock (a one-second tick that skips a beat is worse
     * than a duplicate attempt), so the claim is what makes the duplicate a
     * no-op. Same shape as the game timer's claim.
     */
    fun claimExpiry(sessionId: String): Boolean =
        redisTemplate
            .opsForValue()
            .setIfAbsent("$EXPIRY_LOCK_PREFIX$sessionId", "1", EXPIRY_LOCK_TTL) == true

    private fun activeKey(userId: Long) = "$ACTIVE_KEY_PREFIX$userId"

    companion object {
        private const val ACTIVE_KEY_PREFIX = "puzzle:active:"
        private const val SUBMIT_KEY_PREFIX = "puzzle:submit:"
        private const val EXPIRY_LOCK_PREFIX = "puzzle:expiry:"
        private const val DEADLINES_KEY = "puzzle:deadlines"

        private val ACTIVE_TTL: Duration = Duration.ofHours(2)
        private val SUBMIT_WINDOW: Duration = Duration.ofSeconds(2)
        private val EXPIRY_LOCK_TTL: Duration = Duration.ofSeconds(30)

        private const val SUBMIT_BURST = 6L
    }
}
