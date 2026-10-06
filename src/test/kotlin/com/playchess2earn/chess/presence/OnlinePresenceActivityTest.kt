package com.playchess2earn.chess.presence

import com.playchess2earn.chess.shared.replica.Replica
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * The activity stamp behind the catalog's idle status.
 *
 * A sorted set rather than a key per user, and that is the point of these tests:
 * `onlineUserIds` already pays for a `KEYS` scan on every catalog request, and a
 * second key family would double it. "Who has been active since T" has to be one
 * ranged read.
 */
class OnlinePresenceActivityTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSetOps = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    private val repository = mock(UserPresenceRepository::class.java)

    private val now: Instant = Instant.parse("2026-08-27T21:15:00Z")

    private val service =
        OnlinePresenceService(
            redisTemplate = redisTemplate,
            userPresenceRepository = repository,
            replica = mock(Replica::class.java),
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun stubRedis() {
        given(redisTemplate.opsForZSet()).willReturn(zSetOps)
    }

    @Test
    fun `activity is one scored member, not a key of its own`() {
        service.markActive(7L)

        val key = ArgumentCaptor.forClass(String::class.java)
        val member = ArgumentCaptor.forClass(Any::class.java)
        val score = ArgumentCaptor.forClass(Double::class.java)

        verify(zSetOps).add(nn(key.capture()), nn(member.capture()), score.capture())
        assertThat(key.value).isEqualTo("presence:activity")
        assertThat(member.value).isEqualTo("7")
        assertThat(score.value).isEqualTo(now.toEpochMilli().toDouble())
    }

    @Test
    fun `who is active is a ranged read, never a key scan`() {
        given(zSetOps.rangeByScore(anyString(), anyDouble(), anyDouble())).willReturn(setOf("7", "8"))

        assertThat(service.activeUserIds(now.minusSeconds(300))).containsExactlyInAnyOrder(7L, 8L)

        val from = ArgumentCaptor.forClass(Double::class.java)

        verify(zSetOps).rangeByScore(anyString(), from.capture(), anyDouble())
        assertThat(from.value).isEqualTo(now.minusSeconds(300).toEpochMilli().toDouble())
        verify(redisTemplate, never()).keys(anyString())
    }

    @Test
    fun `nothing recorded means nobody is active, not an error`() {
        given(zSetOps.rangeByScore(anyString(), anyDouble(), anyDouble())).willReturn(null)

        assertThat(service.activeUserIds(now)).isEmpty()
    }

    @Test
    fun `a Redis outage never breaks the message that triggered the stamp`() {
        // markActive runs on every SEND and SUBSCRIBE. A throw here would take
        // the frame down with it.
        willThrow(RuntimeException("redis down")).given(zSetOps).add(anyString(), nn(any()), anyDouble())

        assertThatCode { service.markActive(7L) }.doesNotThrowAnyException()
    }

    @Test
    fun `trimming drops everything older than the cutoff`() {
        service.trimActivityBefore(now.minusSeconds(3600))

        verify(zSetOps).removeRangeByScore(
            "presence:activity",
            0.0,
            now.minusSeconds(3600).toEpochMilli().toDouble(),
        )
    }
}
