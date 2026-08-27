package com.playchess2earn.chess.presence

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.SetOperations
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional

/**
 * When an account was last known to be connected.
 *
 * Redis knows who is connected *now* and forgets in twelve hours, which is why
 * the stamp is a row: "last seen three days ago" is a sentence a key with a TTL
 * cannot say.
 */
class OnlinePresenceStampTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val setOps = mock(SetOperations::class.java) as SetOperations<String, Any>

    private val repository = mock(UserPresenceRepository::class.java)

    private val now = Instant.parse("2026-08-27T21:15:00Z")

    private val service =
        OnlinePresenceService(
            redisTemplate = redisTemplate,
            userPresenceRepository = repository,
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun stubRedis() {
        given(redisTemplate.opsForSet()).willReturn(setOps)
    }

    @Test
    fun `closing the last session records when they were here`() {
        given(setOps.size(nn(any()))).willReturn(0L)

        assertThat(service.markOffline(7L, "session-a")).isTrue()

        verify(repository).stamp(7L, now)
    }

    @Test
    fun `opening a session records it too`() {
        // A node that dies without emitting DISCONNECT never stamps a
        // departure, and its Redis key just expires. Without a stamp on the way
        // in, that account's last sighting would be whenever it last managed to
        // disconnect cleanly — which can be days before it was really here.
        given(setOps.size(nn(any()))).willReturn(1L)

        assertThat(service.markOnline(7L, "session-a")).isTrue()

        verify(repository).stamp(7L, now)
    }

    @Test
    fun `a second tab is not somebody arriving`() {
        given(setOps.size(nn(any()))).willReturn(2L)

        assertThat(service.markOnline(7L, "session-b")).isFalse()
    }

    @Test
    fun `a stamp that fails never costs a session its handling`() {
        // markOnline and markOffline also start and stop the grace windows on
        // live games. A database blip must not take a player's clock with it.
        given(setOps.size(nn(any()))).willReturn(0L)
        willThrow(RuntimeException("no database")).given(repository).stamp(anyLong(), nn(any()))

        assertThatCode { service.markOffline(7L, "session-a") }.doesNotThrowAnyException()
    }

    @Test
    fun `an account with no row has never been seen`() {
        given(repository.findById(7L)).willReturn(Optional.empty())

        assertThat(service.lastSeenAt(7L)).isNull()
    }

    @Test
    fun `a stored stamp reads back`() {
        given(repository.findById(7L)).willReturn(Optional.of(UserPresence(userId = 7L, lastSeenAt = now)))

        assertThat(service.lastSeenAt(7L)).isEqualTo(now)
    }

    @Test
    fun `online is a live session, not a stamp`() {
        given(setOps.size("presence:online:7")).willReturn(1L)
        given(setOps.size("presence:online:8")).willReturn(0L)

        assertThat(service.isOnline(7L)).isTrue()
        assertThat(service.isOnline(8L)).isFalse()
    }
}
