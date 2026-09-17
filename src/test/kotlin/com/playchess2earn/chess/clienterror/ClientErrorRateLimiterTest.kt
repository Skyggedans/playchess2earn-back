package com.playchess2earn.chess.clienterror

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration

/**
 * The intake budget, against a Redis that behaves like Redis.
 *
 * INCR is answered per key from a map rather than stubbed with a bare number,
 * so the first-hit detection is exercised for what it is: a key that did not
 * exist answers exactly the delta, and only then must the TTL be set. A
 * limiter that increments by the batch size and still looks for `== 1` never
 * expires anything and locks every caller out after one minute's worth.
 */
class ClientErrorRateLimiterTest {
    private val redis = mock(StringRedisTemplate::class.java)

    @Suppress("UNCHECKED_CAST")
    private val values = mock(ValueOperations::class.java) as ValueOperations<String, String>

    private val props = ClientErrorProperties(maxPerMinute = 60, globalMaxPerMinute = 600)

    /** What each key currently counts. */
    private val counts = mutableMapOf<String, Long>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        given(redis.opsForValue()).willReturn(values)

        given(values.increment(nn(anyString()), anyLong())).willAnswer { invocation ->
            val key = invocation.getArgument<String>(0)
            val delta = invocation.getArgument<Long>(1)

            counts.merge(key, delta, Long::plus)
        }
    }

    private fun limiter(properties: ClientErrorProperties = props) = ClientErrorRateLimiter(redis, properties)

    @Test
    fun `the first hit on a key starts its window`() {
        assertThat(limiter().allow("u:7", 3)).isTrue()

        verify(redis).expire(eq("clienterror:rate:u:7"), nn(any(Duration::class.java)))
        verify(redis).expire(eq("clienterror:rate:global"), nn(any(Duration::class.java)))
    }

    @Test
    fun `a later hit inside the window does not restart it`() {
        // Restarting the TTL on every hit would let a steady drip hold the
        // window open forever and never reset the count.
        val limiter = limiter()

        limiter.allow("u:7", 3)
        limiter.allow("u:7", 3)

        verify(redis).expire(eq("clienterror:rate:u:7"), nn(any(Duration::class.java)))
    }

    @Test
    fun `the last report of the budget still passes`() {
        counts["clienterror:rate:u:7"] = 55L

        assertThat(limiter().allow("u:7", 5)).isTrue()
    }

    @Test
    fun `a batch past the caller's budget is refused`() {
        counts["clienterror:rate:u:7"] = 58L

        assertThat(limiter().allow("u:7", 3)).isFalse()
    }

    @Test
    fun `a batch past the global budget is refused whoever sends it`() {
        // The per-caller key is spoofable for anonymous callers; this is the
        // ceiling that holds when somebody rotates addresses.
        counts["clienterror:rate:global"] = 599L

        assertThat(limiter().allow("ip:203.0.113.9", 2)).isFalse()
    }

    @Test
    fun `budgets are per caller, not shared`() {
        counts["clienterror:rate:u:7"] = 60L

        assertThat(limiter().allow("u:8", 1)).isTrue()
    }

    @Test
    fun `an empty batch costs nothing and never reaches Redis`() {
        assertThat(limiter().allow("u:7", 0)).isTrue()

        verifyNoInteractions(redis)
    }

    @Test
    fun `it fails open when Redis cannot answer`() {
        // A cache outage must not silence the one channel that reports outages.
        given(values.increment(nn(anyString()), anyLong())).willThrow(RedisConnectionFailureException("down"))

        assertThat(limiter().allow("u:7", 1)).isTrue()
        verify(redis, never()).expire(nn(anyString()), nn(any(Duration::class.java)))
    }
}
