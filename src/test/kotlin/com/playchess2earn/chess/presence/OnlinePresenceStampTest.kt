package com.playchess2earn.chess.presence

import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.replica.ReplicaProperties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional

/**
 * When an account was last known to be connected.
 *
 * Redis knows who is connected *now*, which is why the stamp is a row: "last
 * seen three days ago" is a sentence Redis cannot say.
 */
class OnlinePresenceStampTest : RedisTest() {
    private val repository = mock(UserPresenceRepository::class.java)

    private val now = Instant.parse("2026-08-27T21:15:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val replica = Replica(redisTemplate, ReplicaProperties(), clock)

    private val service =
        OnlinePresenceService(
            redisTemplate = redisTemplate,
            userPresenceRepository = repository,
            replica = replica,
            clock = clock,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun alive() {
        replica.refresh()
    }

    @Test
    fun `closing the last session records when they were here`() {
        service.markOnline(7L, "session-a")

        assertThat(service.markOffline(7L, "session-a")).isTrue()

        verify(repository, org.mockito.Mockito.times(2)).stamp(7L, now)
    }

    @Test
    fun `opening a session records it too`() {
        // A node that dies without emitting DISCONNECT never stamps a
        // departure itself. Without a stamp on the way in, that account's last
        // sighting would be whenever it last managed to disconnect cleanly —
        // which can be days before it was really here.
        assertThat(service.markOnline(7L, "session-a")).isTrue()

        verify(repository).stamp(7L, now)
    }

    @Test
    fun `a session pruned from a crashed replica is stamped with when that replica was last alive`() {
        // Pruning is the departure for those sessions (EG-504). Stamped "now",
        // the profile would say "seen a minute ago" of someone gone since the
        // crash.
        val lastAlive = now.minusSeconds(40)

        service.markOnline(7L, "session-a")
        redisTemplate.delete(Replica.markKey(replica.id))

        assertThat(service.pruneSession(replica.id, 7L, "session-a", lastAlive)).isTrue()

        verify(repository).stamp(7L, lastAlive)
    }

    @Test
    fun `a prune refused because the replica lives stamps nothing`() {
        service.markOnline(7L, "session-a")

        assertThat(service.pruneSession(replica.id, 7L, "session-a", now.minusSeconds(40))).isNull()

        verify(repository, never()).stamp(7L, now.minusSeconds(40))
    }

    @Test
    fun `a second tab is not somebody arriving`() {
        service.markOnline(7L, "session-a")

        assertThat(service.markOnline(7L, "session-b")).isFalse()
    }

    @Test
    fun `a stamp that fails never costs a session its handling`() {
        // markOnline and markOffline also start and stop the grace windows on
        // live games. A database blip must not take a player's clock with it.
        willThrow(RuntimeException("no database")).given(repository).stamp(anyLong(), nn(any()))

        assertThatCode {
            assertThat(service.markOnline(7L, "session-a")).isTrue()
            assertThat(service.markOffline(7L, "session-a")).isTrue()
        }.doesNotThrowAnyException()
    }

    @Test
    fun `an account with no row has never been seen`() {
        org.mockito.BDDMockito
            .given(repository.findById(7L))
            .willReturn(Optional.empty())

        assertThat(service.lastSeenAt(7L)).isNull()
    }

    @Test
    fun `a stored stamp reads back`() {
        org.mockito.BDDMockito
            .given(repository.findById(7L))
            .willReturn(Optional.of(UserPresence(userId = 7L, lastSeenAt = now)))

        assertThat(service.lastSeenAt(7L)).isEqualTo(now)
    }

    @Test
    fun `online is a live session, not a stamp`() {
        service.markOnline(7L, "session-a")

        assertThat(service.isOnline(7L)).isTrue()
        assertThat(service.isOnline(8L)).isFalse()
    }
}
