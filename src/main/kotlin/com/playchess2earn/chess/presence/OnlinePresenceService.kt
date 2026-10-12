package com.playchess2earn.chess.presence

import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.replica.runScript
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ScanOptions
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant

/**
 * Tracks which users are connected right now, derived from STOMP session
 * connect/disconnect (see WebSocketEventListener). One Redis SET per user holds
 * their live sessions, so multiple tabs count as one online user and the last
 * tab closing marks them offline. Redis (not JVM memory) so presence is shared
 * across instances behind the load balancer.
 *
 * Each member is `{replica id}|{session id}`: it names the [Replica] holding the
 * session (EG-504). A replica that dies without a graceful shutdown never
 * handles its sessions' DISCONNECT, and their members used to stay for good --
 * a TTL on the set did not help, because every new session of the user
 * refreshed it. Now the live replicas prune a dead one's members through its
 * index, and the set has no TTL at all: one TTL covers every member at once, so
 * a set kept alive by two tabs would expire with both inside, and the next
 * close would read "last session" with a tab still open.
 *
 * Arriving and leaving are each one Lua call that changes the set and reads it
 * in the same step, so of two sessions opening at once exactly one is the user
 * arriving, and of two closing exactly one is the user leaving. A departure is
 * also written to `presence:departing` in that same call, and stays there
 * until its grace windows are armed ([departed]): the removal cannot be taken
 * back, so a departure whose windows failed is retried ([departuresBefore]),
 * never lost.
 *
 * None of these is @Transactional: the last-seen stamp runs in a transaction
 * of its own (UserPresenceRepository.stamp), so a refused stamp never fails a
 * commit that comes after Redis has spoken.
 *
 * Activity — the input to IDLE — is a separate, single sorted set keyed by time.
 * Deliberately not a second key family: [onlineUserIds] already pays for a
 * `KEYS` scan on every catalog request, and mirroring that shape would double
 * it. A ZSET answers "who has been active since T" as one ranged read.
 */
@Service
class OnlinePresenceService(
    private val redisTemplate: RedisTemplate<String, Any>,
    private val userPresenceRepository: UserPresenceRepository,
    private val replica: Replica,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** Returns true when this was the user's first live session — they just came online. */
    fun markOnline(
        userId: Long,
        sessionId: String,
    ): Boolean {
        val arrived = redisTemplate.runScript(ADD, listOf(userKey(userId)), member(replica.id, sessionId)) == ARRIVED

        // Stamped on the way in as well as on the way out. Without it, an
        // account whose departure was never stamped -- its replica crashed
        // and the prune could not -- would read as last seen whenever it
        // last disconnected cleanly, which can be days before it was here.
        stampLastSeen(userId, Instant.now(clock))
        // A session that has only just opened is activity in its own right.
        markActive(userId)

        return arrived
    }

    /** Returns true when this was the user's last live session — they just went offline. */
    fun markOffline(
        userId: Long,
        sessionId: String,
    ): Boolean {
        // Redis auto-deletes the key once its set is empty, so a user with no
        // remaining sessions simply disappears from [onlineUserIds].
        val result = remove(replica.id, userId, sessionId, onlyIfDead = false)

        stampLastSeen(userId, Instant.now(clock))

        return result == LEFT
    }

    /**
     * Removes the session [replicaId] held for [userId], once that replica is
     * dead (EG-504): the departure its DISCONNECT never made.
     *
     * Returns true when it was the user's last session, false when another
     * remains or another caller pruned it first, and null when the replica's
     * mark turned out to be alive -- checked in the same call that removes, so
     * a replica that refreshed in between keeps its session. The departure is
     * stamped at [lastSeen], the dead replica's last refresh: "seen a minute
     * ago" of someone gone since the crash would be wrong.
     */
    fun pruneSession(
        replicaId: String,
        userId: Long,
        sessionId: String,
        lastSeen: Instant,
    ): Boolean? {
        val result = remove(replicaId, userId, sessionId, onlyIfDead = true)

        if (result == REFUSED) return null
        if (result != ABSENT) stampLastSeen(userId, lastSeen)

        return result == LEFT
    }

    private fun remove(
        replicaId: String,
        userId: Long,
        sessionId: String,
        onlyIfDead: Boolean,
    ): Long? =
        redisTemplate.runScript(
            REMOVE,
            listOf(userKey(userId), Replica.markKey(replicaId), DEPARTING_KEY),
            member(replicaId, sessionId),
            if (onlyIfDead) "1" else "0",
            Instant.now(clock).toEpochMilli().toString(),
            userId.toString(),
        )

    /** [userId]'s departure is fully handled: their grace windows are armed. */
    fun departed(userId: Long) {
        val _ = redisTemplate.runScript(DEPARTED, listOf(DEPARTING_KEY), userId.toString())
    }

    /** The users whose departure, recorded before [at], is not handled yet. */
    fun departuresBefore(at: Instant): List<Long> =
        redisTemplate
            .runScript(DEPARTURES, listOf(DEPARTING_KEY), at.toEpochMilli().toString())
            .orEmpty()
            .mapNotNull { it.toString().toLongOrNull() }

    /**
     * Whether [userId] has a live session right now.
     *
     * Only sessions of a replica whose mark is alive count, so a crash's ghost
     * keeps nobody online even before the prune reaches it. A member written
     * before EG-504 names no replica and counts as alive while
     * [Replica.legacyAlive] says so.
     */
    fun isOnline(userId: Long): Boolean = userId in areOnline(listOf(userId))

    /**
     * Which of [userIds] have a live session right now, as [isOnline] judges
     * each, in one Redis call: a lobby page asks for all its players at once
     * (EG-511).
     */
    fun areOnline(userIds: Collection<Long>): Set<Long> {
        if (userIds.isEmpty()) return emptySet()

        val ordered = userIds.distinct()
        val live =
            redisTemplate
                .runScript(
                    LIVE,
                    ordered.map { userKey(it) },
                    Replica.MARK_PREFIX,
                    if (replica.legacyAlive()) "1" else "0",
                ).orEmpty()

        return ordered.filterIndexed { index, _ -> live.getOrNull(index) == 1L }.toSet()
    }

    /**
     * Which of [sessions] (session id → user id), all held by this replica,
     * have no member in their user's set: pruned while this replica's mark had
     * lapsed, or never written because the write failed.
     */
    fun missingSessions(sessions: Map<String, Long>): Set<String> {
        if (sessions.isEmpty()) return emptySet()

        val ordered = sessions.entries.toList()
        val present =
            redisTemplate
                .runScript(
                    HELD,
                    ordered.map { userKey(it.value) },
                    *ordered.map { member(replica.id, it.key) }.toTypedArray(),
                ).orEmpty()

        return ordered.filterIndexed { index, _ -> present.getOrNull(index) != 1L }.map { it.key }.toSet()
    }

    /**
     * Removes every member that names no replica, written by a version before
     * EG-504, and returns the users it took offline: their last member went
     * with it. Run once, after the transition ([Replica.claimLegacySweep]).
     */
    fun sweepUntagged(): List<Long> =
        redisTemplate
            .scan(
                ScanOptions
                    .scanOptions()
                    .match("$KEY_PREFIX*")
                    .count(SCAN_BATCH)
                    .build(),
            ).use { keys -> keys.asSequence().toList() }
            .mapNotNull { key -> key.removePrefix(KEY_PREFIX).toLongOrNull()?.let { key to it } }
            .filter { (key, userId) ->
                redisTemplate.runScript(
                    SWEEP,
                    listOf(key, DEPARTING_KEY),
                    Instant.now(clock).toEpochMilli().toString(),
                    userId.toString(),
                ) == 1L
            }.map { (_, userId) -> userId }

    /**
     * When [userId] was last known to be connected, or null if never.
     *
     * Only meaningful while they are offline: for a connected account the stamp
     * is whenever their newest session opened, not "now".
     */
    fun lastSeenAt(userId: Long): Instant? = userPresenceRepository.findById(userId).orElse(null)?.lastSeenAt

    /** [lastSeenAt] for each of [userIds] ever seen, in one query. */
    fun lastSeenAt(userIds: Collection<Long>): Map<Long, Instant> {
        if (userIds.isEmpty()) return emptyMap()

        return userPresenceRepository.findAllById(userIds).associate { it.userId to it.lastSeenAt }
    }

    /**
     * A stamp must never cost a session its connect or disconnect handling —
     * those also start grace windows on live games.
     */
    private fun stampLastSeen(
        userId: Long,
        at: Instant,
    ) {
        // The Result is dropped on purpose: a failed stamp is swallowed, not reported.
        val _ = runCatching { userPresenceRepository.stamp(userId, at) }
    }

    /** The ids of every currently-connected user. */
    fun onlineUserIds(): Set<Long> =
        (redisTemplate.keys("$KEY_PREFIX*") ?: emptySet())
            .mapNotNull { it.removePrefix(KEY_PREFIX).toLongOrNull() }
            .toSet()

    /**
     * Records that [userId] just did something on the realtime channel.
     *
     * Called from every SEND and SUBSCRIBE, so it must stay one O(log n) write
     * and must never throw into the message path.
     */
    fun markActive(userId: Long) {
        // The Result is dropped on purpose: a failed stamp is swallowed, not reported.
        val _ =
            runCatching {
                redisTemplate.opsForZSet().add(ACTIVITY_KEY, userId.toString(), Instant.now(clock).toEpochMilli().toDouble())
            }
    }

    /** The ids of everyone who has been active since [since]. */
    fun activeUserIds(since: Instant): Set<Long> =
        (
            redisTemplate.opsForZSet().rangeByScore(ACTIVITY_KEY, since.toEpochMilli().toDouble(), Double.MAX_VALUE)
                ?: emptySet()
        ).mapNotNull { it.toString().toLongOrNull() }
            .toSet()

    /**
     * Drops activity stamps older than [before]. The set is otherwise unbounded:
     * nothing removes a member when its user disconnects, because the disconnect
     * is exactly the moment their last activity matters most.
     */
    fun trimActivityBefore(before: Instant) {
        // The Result is dropped on purpose: a failed trim is swallowed, not reported.
        val _ =
            runCatching {
                redisTemplate.opsForZSet().removeRangeByScore(ACTIVITY_KEY, 0.0, before.toEpochMilli().toDouble())
            }
    }

    private fun userKey(userId: Long) = "$KEY_PREFIX$userId"

    /** A session as its user's set holds it: plain, not JSON, and naming its replica. */
    private fun member(
        replicaId: String,
        sessionId: String,
    ) = "$replicaId|$sessionId"

    companion object {
        private const val KEY_PREFIX = "presence:online:"
        private const val ACTIVITY_KEY = "presence:activity"
        private const val DEPARTING_KEY = "presence:departing"
        private const val SCAN_BATCH = 500L

        private const val ARRIVED = 1L
        private const val REFUSED = -1L
        private const val ABSENT = 0L
        private const val LEFT = 2L

        /**
         * A member that names its replica: a replica id (a UUID) and a bar. A
         * member from before EG-504 is a JSON string, quotes first, and never
         * matches.
         */
        private const val TAGGED = "'^([%x%-]+)|'"

        /** KEYS set; ARGV member. 1 when the set was empty before: the user arrived. */
        private val ADD =
            RedisScript.of(
                """
                local added = redis.call('SADD', KEYS[1], ARGV[1])
                redis.call('PERSIST', KEYS[1])
                if added == 1 and redis.call('SCARD', KEYS[1]) == 1 then return 1 end
                return 0
                """.trimIndent(),
                Long::class.java,
            )

        /**
         * KEYS set, the member's replica's mark, departing; ARGV member,
         * only-if-dead, now, user. -1 refused (the replica is alive), 0
         * absent, 1 removed, 2 removed and the set is empty: the user left,
         * and the departure is recorded.
         */
        private val REMOVE =
            RedisScript.of(
                """
                if ARGV[2] == '1' and redis.call('EXISTS', KEYS[2]) == 1 then return -1 end
                if redis.call('SREM', KEYS[1], ARGV[1]) == 0 then return 0 end
                if redis.call('SCARD', KEYS[1]) == 0 then
                  redis.call('ZADD', KEYS[3], ARGV[3], ARGV[4])
                  return 2
                end
                return 1
                """.trimIndent(),
                Long::class.java,
            )

        private val DEPARTED = RedisScript.of("return redis.call('ZREM', KEYS[1], ARGV[1])", Long::class.java)

        private val DEPARTURES = RedisScript.of("return redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', '(' .. ARGV[1])", List::class.java)

        /**
         * KEYS the users' sets; ARGV mark prefix, whether untagged members
         * count. 1 or 0 for each set: whether one of its members is alive.
         */
        private val LIVE =
            RedisScript.of(
                """
                local live = {}
                for i, key in ipairs(KEYS) do
                  live[i] = 0
                  for _, m in ipairs(redis.call('SMEMBERS', key)) do
                    local replica = string.match(m, $TAGGED)
                    if (replica and redis.call('EXISTS', ARGV[1] .. replica) == 1) or (not replica and ARGV[2] == '1') then
                      live[i] = 1
                      break
                    end
                  end
                end
                return live
                """.trimIndent(),
                List::class.java,
            )

        /** KEYS the sets; ARGV the members, pairwise. 1 or 0 for each. */
        private val HELD =
            RedisScript.of(
                """
                local held = {}
                for i, key in ipairs(KEYS) do held[i] = redis.call('SISMEMBER', key, ARGV[i]) end
                return held
                """.trimIndent(),
                List::class.java,
            )

        /**
         * KEYS set, departing; ARGV now, user. Removes the members that name
         * no replica; 1 when that emptied the set, and the departure is
         * recorded.
         */
        private val SWEEP =
            RedisScript.of(
                """
                local removed = 0
                for _, m in ipairs(redis.call('SMEMBERS', KEYS[1])) do
                  if not string.match(m, $TAGGED) then removed = removed + redis.call('SREM', KEYS[1], m) end
                end
                if removed > 0 and redis.call('SCARD', KEYS[1]) == 0 then
                  redis.call('ZADD', KEYS[2], ARGV[1], ARGV[2])
                  return 1
                end
                return 0
                """.trimIndent(),
                Long::class.java,
            )
    }
}
