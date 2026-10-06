package com.playchess2earn.chess.shared.replica

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.RedisTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

/**
 * A replica's liveness mark, the registry of replicas and the index of the
 * sessions each one holds (EG-504).
 *
 * A session leaves presence only when its replica handles its DISCONNECT, and a
 * replica that crashes handles none. The mark is how the others find out it is
 * gone, and the index is how they find what it held without scanning keys.
 */
class ReplicaTest : RedisTest() {
    private val start = Instant.parse("2026-10-06T12:00:00Z")
    private val clock = MutableClock(start)

    private fun replica(
        ttl: Duration = Duration.ofSeconds(30),
        refreshEvery: Duration = Duration.ofSeconds(10),
    ) = Replica(redisTemplate, ReplicaProperties(ttl = ttl, refreshEvery = refreshEvery), clock)

    @Test
    fun `a replica that refreshed its mark is alive to the others`() {
        val a = replica()
        val b = replica()

        a.refresh()

        assertThat(b.isAlive(a.id)).isTrue()
        assertThat(b.deadReplicas()).isEmpty()
    }

    @Test
    fun `the mark is refreshed on a thread of its own, whatever the shared scheduler is doing`() {
        // Every @Scheduled method shares one thread (EG-520): a long sweep
        // there would hold the refresh back past the TTL, and the replica
        // would be pruned while it is serving its players. This test's thread
        // is that stuck scheduler.
        val a = replica(ttl = Duration.ofMillis(400), refreshEvery = Duration.ofMillis(100))
        val b = replica()

        a.start()

        try {
            Thread.sleep(1_200)

            assertThat(b.isAlive(a.id)).isTrue()
        } finally {
            a.stop()
        }
    }

    @Test
    fun `a replica whose mark lapsed is dead to the others, with when it was last alive`() {
        val a = replica()
        val b = replica()

        a.refresh()
        clock.advance(Duration.ofSeconds(5))
        b.refresh()
        lapse(a)

        assertThat(b.deadReplicas()).containsExactly(
            org.assertj.core.api.Assertions
                .entry(a.id, start),
        )
        assertThat(b.isAlive(a.id)).isFalse()
    }

    @Test
    fun `a replica never counts itself among the dead`() {
        val a = replica()

        a.refresh()
        lapse(a)

        assertThat(a.deadReplicas()).isEmpty()
    }

    @Test
    fun `a refresh says when the mark had lapsed since the last one`() {
        val a = replica()

        assertThat(a.refresh()).isFalse()
        assertThat(a.refresh()).isFalse()

        lapse(a)

        assertThat(a.refresh()).isTrue()
        assertThat(a.refresh()).isFalse()
    }

    @Test
    fun `the index holds each session with its user, a guest's with none`() {
        val a = replica()

        a.registerSession("s1", 7L)
        a.registerSession("s2", null)

        assertThat(replica().sessionsOf(a.id)).isEqualTo(mapOf("s1" to 7L, "s2" to null))
    }

    @Test
    fun `a dead replica's session is forgotten, a live one's only by the replica itself`() {
        val a = replica()
        val b = replica()

        a.refresh()
        a.registerSession("s1", 7L)

        assertThat(b.forgetSession(a.id, "s1", onlyIfDead = true)).isFalse()
        assertThat(b.sessionsOf(a.id)).containsKey("s1")

        lapse(a)

        assertThat(b.forgetSession(a.id, "s1", onlyIfDead = true)).isTrue()
        assertThat(b.sessionsOf(a.id)).isEmpty()

        a.registerSession("s2", 7L)

        assertThat(a.forgetSession(a.id, "s2", onlyIfDead = false)).isTrue()
        assertThat(a.sessionsOf(a.id)).isEmpty()
    }

    @Test
    fun `a dead replica is struck off once nothing it held is left`() {
        val a = replica()
        val b = replica()

        a.refresh()
        a.registerSession("s1", 7L)
        lapse(a)

        assertThat(b.forgetIfEmpty(a.id)).isFalse()
        assertThat(b.deadReplicas()).containsKey(a.id)

        b.forgetSession(a.id, "s1", onlyIfDead = true)

        assertThat(b.forgetIfEmpty(a.id)).isTrue()
        assertThat(b.deadReplicas()).isEmpty()
    }

    @Test
    fun `members from before EG-504 count as alive for twelve hours from the first start of a version that tags`() {
        val first = replica()

        first.refresh()
        clock.advance(Duration.ofHours(5))

        // A later start, a restart or the other replica, moves nothing.
        val second = replica()

        second.refresh()
        clock.advance(Duration.ofHours(7).minusSeconds(1))

        assertThat(second.legacyAlive()).isTrue()

        clock.advance(Duration.ofSeconds(1))

        assertThat(second.legacyAlive()).isFalse()
        assertThat(first.legacyAlive()).isFalse()
    }

    @Test
    fun `the legacy sweep runs once, after the transition, on a replica up long enough to have outlived the roll`() {
        val early = replica()

        early.refresh()
        clock.advance(Duration.ofHours(12))

        // Just started: a replica of the version before may still be rolling out.
        val fresh = replica()

        fresh.refresh()

        assertThat(fresh.claimLegacySweep()).isFalse()
        assertThat(early.claimLegacySweep()).isTrue()
        assertThat(early.claimLegacySweep()).isFalse()

        clock.advance(Duration.ofHours(1))

        assertThat(fresh.claimLegacySweep()).isFalse()
    }

    @Test
    fun `a legacy sweep whose replica died is claimed again once its claim lapses, and never after it is done`() {
        val a = replica()

        a.refresh()
        clock.advance(Duration.ofHours(13))

        assertThat(a.claimLegacySweep()).isTrue()
        assertThat(redisTemplate.getExpire(LEGACY_CLAIM)).describedAs("the claim lapses").isPositive()

        redisTemplate.delete(LEGACY_CLAIM)

        assertThat(a.claimLegacySweep()).isTrue()

        a.legacySweepDone()
        redisTemplate.delete(LEGACY_CLAIM)

        assertThat(a.claimLegacySweep()).isFalse()
    }

    @Test
    fun `before the transition ends nobody sweeps`() {
        val a = replica()

        a.refresh()
        clock.advance(Duration.ofHours(11))

        assertThat(a.claimLegacySweep()).isFalse()
    }

    /** The mark expires, as it does when the JVM behind it is gone. */
    private fun lapse(replica: Replica) {
        redisTemplate.delete(Replica.markKey(replica.id))
    }

    private companion object {
        const val LEGACY_CLAIM = "presence:legacy:swept"
    }
}
