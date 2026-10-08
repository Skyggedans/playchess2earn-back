package com.playchess2earn.chess.tournament

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * The cross-node state the arena runs on: which tournaments are due a tick,
 * which node is allowed to run one, and which board numbers are taken.
 *
 * All of it lives in Redis rather than in the JVM, because the app runs behind
 * a load balancer — a local set would let two nodes pair the same field twice.
 */
@Component
class TournamentGuard(
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    /**
     * Registers a tournament for its next pairing tick.
     *
     * A sorted set keyed by the due time beats scanning the tournaments table
     * every second, and mirrors how `game` expires its clocks and `puzzle` its
     * deadlines.
     */
    fun scheduleTick(
        tournamentId: String,
        at: Instant,
    ) {
        redisTemplate.opsForZSet().add(TICK_KEY, tournamentId, at.toEpochMilli().toDouble())
    }

    fun clearTick(tournamentId: String) {
        redisTemplate.opsForZSet().remove(TICK_KEY, tournamentId)
    }

    /** Tournaments whose next tick is due, soonest first. */
    fun dueTicks(now: Instant): List<String> = due(TICK_KEY, now)

    /** Registers a tournament for its next lifecycle check (start, finish). */
    fun scheduleLifecycle(
        tournamentId: String,
        at: Instant,
    ) {
        redisTemplate.opsForZSet().add(LIFECYCLE_KEY, tournamentId, at.toEpochMilli().toDouble())
    }

    fun clearLifecycle(tournamentId: String) {
        redisTemplate.opsForZSet().remove(LIFECYCLE_KEY, tournamentId)
    }

    fun dueLifecycles(now: Instant): List<String> = due(LIFECYCLE_KEY, now)

    /**
     * Claims the right to run one tournament's tick.
     *
     * Deliberately never released — it TTLs out just after the tick interval.
     * A filter, not a fence: it keeps most duplicate attempts from reaching the
     * database, but a tick that outlives the TTL is overlapped by the next
     * node's. What keeps two ticks from pairing at once is the arena lock the
     * tick takes in the database ([TournamentRepository.tryLockArena]), which
     * lasts exactly as long as the tick's transaction.
     */
    fun claimTick(tournamentId: String): Boolean =
        redisTemplate
            .opsForValue()
            .setIfAbsent("$TICK_LOCK_PREFIX$tournamentId", "1", TICK_LOCK_TTL) == true

    private fun due(
        key: String,
        now: Instant,
    ): List<String> =
        redisTemplate
            .opsForZSet()
            .rangeByScore(key, 0.0, now.toEpochMilli().toDouble())
            .orEmpty()
            .map { it.toString() }

    private companion object {
        const val TICK_KEY = "tournament:tick:due"
        const val LIFECYCLE_KEY = "tournament:lifecycle:due"
        const val TICK_LOCK_PREFIX = "tournament:tick:lock:"

        val TICK_LOCK_TTL: Duration = Duration.ofSeconds(2)
    }
}
