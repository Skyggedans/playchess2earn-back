package com.playchess2earn.chess.shared.replica

import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * This JVM among the replicas behind the load balancer (EG-504).
 *
 * Presence (a player's sessions, a board's spectators and viewers) lives in
 * Redis so that every replica sees it, and a session leaves it when its replica
 * handles the session's DISCONNECT. A replica that dies without a graceful
 * shutdown (an OOM kill under `-XX:+ExitOnOutOfMemoryError`, `docker kill`, a
 * host fault) handles none, and its sessions used to stay for good: a player
 * held "online" by one never got a grace window again. So every replica:
 *
 *  - has an [id] of its own, new on every start. A restarted container is a new
 *    replica, and what the old JVM held is as dead as a crashed one's. HOSTNAME
 *    survives `docker kill` + `start`, so it would not do.
 *  - keeps a mark, `presence:replica:{id}`, alive by refreshing it every
 *    [ReplicaProperties.refreshEvery] on a thread of its own. On the shared
 *    scheduler thread (EG-520) a long task would hold the refresh back, and the
 *    other replicas would prune this one while it serves its players.
 *  - is listed in `presence:replicas`, scored by its last refresh: the list the
 *    sweep walks to find the dead, and when each was last alive.
 *  - indexes the sessions it holds in `presence:replica-sessions:{id}` (session
 *    id → user id, 0 for a guest). The entry is written before anything else
 *    of the session's and deleted after all of it, so whatever presence a
 *    session has, its replica's index finds it without scanning keys.
 *
 * A check of a mark and the deletion it allows are one Lua call, so a replica
 * that refreshes in between is never pruned.
 */
@Component
class Replica(
    private val redisTemplate: RedisTemplate<String, Any>,
    private val properties: ReplicaProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(Replica::class.java)

    /** This start of this JVM. */
    val id: String = UUID.randomUUID().toString()

    private val startedAt: Instant = clock.instant()

    /** When the first replica that tags its members started (see [legacyAlive]); read back on every refresh. */
    @Volatile
    private var legacySince: Instant? = null

    @Volatile
    private var marked = false

    /** Set by any refresh that found the mark lapsed, until the sweep takes it ([takeLapse]). */
    private val lapsedUntaken = AtomicBoolean(false)

    private val refresher =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "replica-mark").apply { isDaemon = true }
        }

    /**
     * Marks this replica alive before the first CONNECT is handled -- a member
     * written without a mark would be pruned by the next sweep elsewhere -- and
     * keeps refreshing it.
     */
    @PostConstruct
    fun start() {
        refreshQuietly()

        val every = properties.refreshEvery.toMillis()

        refresher.scheduleWithFixedDelay(::refreshQuietly, every, every, TimeUnit.MILLISECONDS)
    }

    @PreDestroy
    fun stop() {
        refresher.shutdownNow()
    }

    /**
     * Refreshes this replica's mark and its place in the registry.
     *
     * Returns true when the mark had lapsed since the last refresh: a pause
     * longer than its TTL, or Redis away for as long. Another replica may have
     * pruned this one's sessions meanwhile; the sweep puts them back.
     */
    fun refresh(): Boolean {
        val now = clock.instant().toEpochMilli()
        val result =
            redisTemplate.runScript(
                REFRESH,
                listOf(markKey(id), REGISTRY, LEGACY_SINCE),
                now.toString(),
                properties.ttl.toMillis().toString(),
                id,
            )

        (result?.getOrNull(1) as? Long)?.let { legacySince = Instant.ofEpochMilli(it) }

        val lapsed = marked && result?.getOrNull(0) != 1L

        marked = true

        if (lapsed) {
            log.warn("Replica {}: its mark had lapsed; another replica may have pruned its sessions", id)
            lapsedUntaken.set(true)
        }

        return lapsed
    }

    private fun refreshQuietly() {
        try {
            val _ = refresh()
        } catch (e: Exception) {
            // Caught, or the executor would never run the refresh again.
            log.warn("Replica {}: could not refresh its mark: {}", id, e.message)
        }
    }

    /**
     * Whether a refresh, on any thread, found the mark lapsed since the last
     * call: the sweep then writes back everything this replica holds, since a
     * prune that stopped half-way leaves no trace it could find otherwise.
     */
    fun takeLapse(): Boolean = lapsedUntaken.getAndSet(false)

    /** Whether [replicaId]'s mark is alive. */
    fun isAlive(replicaId: String): Boolean = redisTemplate.hasKey(markKey(replicaId))

    /** The replicas other than this one whose mark has lapsed, each with when it was last refreshed. */
    fun deadReplicas(): Map<String, Instant> =
        redisTemplate
            .runScript(DEAD, listOf(REGISTRY), MARK_PREFIX, id)
            .orEmpty()
            .map { it.toString() }
            .chunked(2)
            .associate { (replicaId, lastRefresh) -> replicaId to Instant.ofEpochMilli(lastRefresh.toDouble().toLong()) }

    /** Indexes [sessionId] as held here, by [userId] or by a guest. */
    fun registerSession(
        sessionId: String,
        userId: Long?,
    ) {
        val _ = redisTemplate.runScript(REGISTER, listOf(sessionsKey(id)), sessionId, (userId ?: GUEST).toString())
    }

    /** The sessions [replicaId] has indexed, each with its user (null for a guest). */
    fun sessionsOf(replicaId: String): Map<String, Long?> =
        redisTemplate
            .runScript(SESSIONS, listOf(sessionsKey(replicaId)))
            .orEmpty()
            .map { it.toString() }
            .chunked(2)
            .associate { (sessionId, userId) -> sessionId to userId.toLongOrNull()?.takeIf { it != GUEST } }

    /** The user [replicaId] indexed [sessionId] for: null for a guest, or a session it never indexed. */
    fun sessionUser(
        replicaId: String,
        sessionId: String,
    ): Long? =
        redisTemplate
            .runScript(SESSION_USER, listOf(sessionsKey(replicaId)), sessionId)
            ?.toLongOrNull()
            ?.takeIf { it != GUEST }

    /**
     * Drops [sessionId] from [replicaId]'s index, the last step of closing it.
     *
     * With [onlyIfDead], only while that replica's mark stays lapsed, checked in
     * the same call. Returns false when it was refused for that reason.
     */
    fun forgetSession(
        replicaId: String,
        sessionId: String,
        onlyIfDead: Boolean,
    ): Boolean =
        redisTemplate.runScript(
            FORGET_SESSION,
            listOf(sessionsKey(replicaId), markKey(replicaId)),
            sessionId,
            if (onlyIfDead) "1" else "0",
        ) == 1L

    /** Strikes a dead replica off the registry once nothing it held is left. */
    fun forgetIfEmpty(replicaId: String): Boolean =
        redisTemplate.runScript(
            FORGET_REPLICA,
            listOf(markKey(replicaId), sessionsKey(replicaId), REGISTRY),
            replicaId,
        ) == 1L

    /**
     * Whether members that name no replica still count as alive.
     *
     * A version before EG-504 wrote them, and nothing tells a live one from a
     * crash's ghost. So for [ReplicaProperties.legacyGrace] from the first
     * start of a version that names its replica they count as alive and are
     * left alone, and after it as dead (owner decision, EG-504).
     */
    fun legacyAlive(): Boolean {
        val since = legacySince ?: return true

        return clock.instant() < since + properties.legacyGrace
    }

    /**
     * Claims the one sweep of the members that name no replica: once the
     * transition is over, by a replica up long enough that no replica of the
     * version before can still be rolling out. True for one caller at a time,
     * until it is [legacySweepDone]. The claim lapses, so a sweep whose
     * replica died is run again by another; the sweep is idempotent.
     */
    fun claimLegacySweep(): Boolean {
        if (legacyAlive()) return false
        if (Duration.between(startedAt, clock.instant()) < properties.legacySweepUptime) return false
        if (redisTemplate.hasKey(LEGACY_DONE)) return false

        return redisTemplate.opsForValue().setIfAbsent(LEGACY_SWEPT, id, LEGACY_CLAIM_TTL) == true
    }

    /** The legacy sweep is done: no replica runs it again. */
    fun legacySweepDone() {
        redisTemplate.opsForValue().set(LEGACY_DONE, id)
    }

    /** Hands the sweep back after it failed, so the next tick retries it. */
    fun releaseLegacySweep() {
        redisTemplate.delete(LEGACY_SWEPT)
    }

    companion object {
        /** Prefix of every replica's mark; the rest of the key is its [id]. */
        const val MARK_PREFIX = "presence:replica:"

        private const val SESSIONS_PREFIX = "presence:replica-sessions:"
        private const val REGISTRY = "presence:replicas"
        private const val LEGACY_SINCE = "presence:legacy:since"

        /** The claim of the legacy sweep in progress. */
        private const val LEGACY_SWEPT = "presence:legacy:swept"
        private const val LEGACY_DONE = "presence:legacy:done"
        private val LEGACY_CLAIM_TTL: Duration = Duration.ofMinutes(10)

        /** A guest's session in the index: no account to count online. */
        private const val GUEST = 0L

        fun markKey(replicaId: String) = "$MARK_PREFIX$replicaId"

        private fun sessionsKey(replicaId: String) = "$SESSIONS_PREFIX$replicaId"

        /** KEYS mark, registry, legacy-since; ARGV now, ttl ms, id. Returns {mark existed, legacy since}. */
        private val REFRESH =
            RedisScript.of(
                """
                local existed = redis.call('EXISTS', KEYS[1])
                redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
                redis.call('ZADD', KEYS[2], ARGV[1], ARGV[3])
                redis.call('SET', KEYS[3], ARGV[1], 'NX')
                return {existed, tonumber(redis.call('GET', KEYS[3]))}
                """.trimIndent(),
                List::class.java,
            )

        /** KEYS registry; ARGV mark prefix, own id. Returns id, last refresh, … of the dead. */
        private val DEAD =
            RedisScript.of(
                """
                local dead = {}
                local all = redis.call('ZRANGE', KEYS[1], 0, -1, 'WITHSCORES')
                for i = 1, #all, 2 do
                  if all[i] ~= ARGV[2] and redis.call('EXISTS', ARGV[1] .. all[i]) == 0 then
                    table.insert(dead, all[i])
                    table.insert(dead, all[i + 1])
                  end
                end
                return dead
                """.trimIndent(),
                List::class.java,
            )

        private val REGISTER = RedisScript.of("return redis.call('HSET', KEYS[1], ARGV[1], ARGV[2])", Long::class.java)

        private val SESSIONS = RedisScript.of("return redis.call('HGETALL', KEYS[1])", List::class.java)

        private val SESSION_USER = RedisScript.of("return redis.call('HGET', KEYS[1], ARGV[1])", String::class.java)

        /** KEYS index, mark; ARGV session, only-if-dead. 1 forgotten, 0 refused: the replica is alive. */
        private val FORGET_SESSION =
            RedisScript.of(
                """
                if ARGV[2] == '1' and redis.call('EXISTS', KEYS[2]) == 1 then return 0 end
                redis.call('HDEL', KEYS[1], ARGV[1])
                return 1
                """.trimIndent(),
                Long::class.java,
            )

        /** KEYS mark, index, registry; ARGV id. 1 struck off. */
        private val FORGET_REPLICA =
            RedisScript.of(
                """
                if redis.call('EXISTS', KEYS[1]) == 1 or redis.call('HLEN', KEYS[2]) > 0 then return 0 end
                redis.call('ZREM', KEYS[3], ARGV[1])
                return 1
                """.trimIndent(),
                Long::class.java,
            )
    }
}
