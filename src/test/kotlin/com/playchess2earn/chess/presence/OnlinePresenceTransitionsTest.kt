package com.playchess2earn.chess.presence

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.replica.ReplicaProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A user's arrival and departure, as their set of live sessions decides them
 * (EG-504).
 *
 * Each member names the replica holding the session, and every transition is
 * one Lua call that changes the set and reads it in the same step. Before,
 * SADD/SREM and SCARD were separate calls, so two sessions opening at once
 * could both read two and nobody arrived.
 */
class OnlinePresenceTransitionsTest : RedisTest() {
    private val clock = MutableClock(Instant.parse("2026-10-06T12:00:00Z"))
    private val repository = mock(UserPresenceRepository::class.java)
    private val a = Replica(redisTemplate, ReplicaProperties(), clock)
    private val b = Replica(redisTemplate, ReplicaProperties(), clock)
    private val onA = OnlinePresenceService(redisTemplate, repository, a, clock)
    private val onB = OnlinePresenceService(redisTemplate, repository, b, clock)

    @BeforeEach
    fun bothAlive() {
        a.refresh()
        b.refresh()
    }

    @Test
    fun `of two sessions opening at once exactly one is the user arriving, and of two closing exactly one is the user leaving`() {
        val pool = Executors.newFixedThreadPool(2)

        try {
            repeat(300) { round ->
                val userId = round + 1L
                val barrier = CyclicBarrier(2)
                val sessions = listOf("s$round-1", "s$round-2")

                val arrived =
                    sessions
                        .map { sid ->
                            pool.submit<Boolean> {
                                barrier.await()
                                onA.markOnline(userId, sid)
                            }
                        }.map { it.get() }

                assertThat(arrived).describedAs("round %d, opening", round).containsExactlyInAnyOrder(true, false)

                val left =
                    sessions
                        .map { sid ->
                            pool.submit<Boolean> {
                                barrier.await()
                                onA.markOffline(userId, sid)
                            }
                        }.map { it.get() }

                assertThat(left).describedAs("round %d, closing", round).containsExactlyInAnyOrder(true, false)
            }
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `closing one of two tabs is not the user leaving, closing the other is`() {
        assertThat(onA.markOnline(7L, "tab-1")).isTrue()
        assertThat(onB.markOnline(7L, "tab-2")).isFalse()

        assertThat(onA.markOffline(7L, "tab-1")).isFalse()
        assertThat(onA.isOnline(7L)).isTrue()

        assertThat(onB.markOffline(7L, "tab-2")).isTrue()
        assertThat(onA.isOnline(7L)).isFalse()
    }

    @Test
    fun `a user's sessions never expire under them`() {
        // One TTL covers every member at once. Two tabs keep a set alive past
        // any TTL set when it was made, and it would expire with both inside:
        // the next close would then read "last session" with a tab still open,
        // and a connected player would be forfeited.
        onA.markOnline(7L, "tab-1")
        onB.markOnline(7L, "tab-2")
        onA.markOffline(7L, "tab-1")

        assertThat(redisTemplate.getExpire(KEY_7)).isEqualTo(-1L)
    }

    @Test
    fun `a set an older version gave a TTL loses it once a session of this one joins`() {
        redisTemplate.opsForSet().add(KEY_7, "old-session")
        redisTemplate.expire(KEY_7, Duration.ofHours(12))

        onA.markOnline(7L, "tab-1")

        assertThat(redisTemplate.getExpire(KEY_7)).isEqualTo(-1L)
    }

    @Test
    fun `online counts only sessions held by a live replica`() {
        onA.markOnline(7L, "s1")

        lapse(a)

        assertThat(onB.isOnline(7L)).isFalse()

        a.refresh()

        assertThat(onB.isOnline(7L)).isTrue()
    }

    @Test
    fun `a dead replica's session is pruned, and the last one takes the user offline`() {
        onA.markOnline(7L, "s1")

        assertThat(onB.pruneSession(a.id, 7L, "s1", clock.instant())).describedAs("while alive").isNull()

        lapse(a)

        assertThat(onB.pruneSession(a.id, 7L, "s1", clock.instant())).isTrue()
        assertThat(onB.pruneSession(a.id, 7L, "s1", clock.instant())).describedAs("once only").isFalse()
        assertThat(redisTemplate.hasKey(KEY_7)).isFalse()
    }

    @Test
    fun `a pruned session is not the last while the user holds another on a live replica`() {
        onA.markOnline(7L, "s1")
        onB.markOnline(7L, "s2")

        lapse(a)

        assertThat(onB.pruneSession(a.id, 7L, "s1", clock.instant())).isFalse()
        assertThat(onB.isOnline(7L)).isTrue()
        assertThat(onB.markOffline(7L, "s2")).isTrue()
    }

    @Test
    fun `this replica's sessions missing from their sets are found`() {
        onA.markOnline(7L, "s1")
        onA.markOnline(8L, "s2")
        redisTemplate.delete("presence:online:8")

        assertThat(onA.missingSessions(mapOf("s1" to 7L, "s2" to 8L))).containsExactly("s2")
    }

    @Test
    fun `a member from before EG-504 counts as alive during the transition and as dead after it`() {
        redisTemplate.opsForSet().add(KEY_7, "old-session")

        assertThat(onB.isOnline(7L)).isTrue()

        clock.advance(Duration.ofHours(12))

        assertThat(onB.isOnline(7L)).isFalse()
    }

    @Test
    fun `the legacy sweep removes the members that name no replica and reports whom it took offline`() {
        redisTemplate.opsForSet().add(KEY_7, "old-session")
        redisTemplate.opsForSet().add("presence:online:8", "old-session-2")
        onB.markOnline(8L, "s8")
        onB.markOnline(9L, "s9")

        assertThat(onB.sweepUntagged()).containsExactly(7L)

        assertThat(redisTemplate.hasKey(KEY_7)).isFalse()
        assertThat(onB.isOnline(8L)).isTrue()
        assertThat(onB.markOffline(8L, "s8")).describedAs("the sweep took the ghost that blocked it").isTrue()
        assertThat(onB.isOnline(9L)).isTrue()
    }

    /** The mark expires, as it does when the JVM behind it is gone. */
    private fun lapse(replica: Replica) {
        redisTemplate.delete(Replica.markKey(replica.id))
    }

    private companion object {
        const val KEY_7 = "presence:online:7"
    }
}
