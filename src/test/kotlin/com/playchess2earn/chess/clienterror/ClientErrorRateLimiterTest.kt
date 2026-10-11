package com.playchess2earn.chess.clienterror

import com.playchess2earn.chess.shared.redis.stubWindowCounter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration

/**
 * The intake budget, against a counter that behaves like Redis's.
 *
 * Each hit is answered per key from a map rather than stubbed with a bare
 * number, so the keying and the batch size are exercised for what they are.
 * The window each key gets is CounterWindowTest's, on a real Redis (EG-526).
 */
class ClientErrorRateLimiterTest {
    private val redis = mock(StringRedisTemplate::class.java)

    private val props = ClientErrorProperties(maxPerMinute = 60, globalMaxPerMinute = 600)

    /** What each key currently counts. */
    private val counts = mutableMapOf<String, Long>()

    /** The window each hit asked for. */
    private val windows = mutableListOf<Duration>()

    @BeforeEach
    fun setUp() {
        stubWindowCounter(redis) { hit ->
            windows += hit.window

            counts.merge(hit.key, hit.by, Long::plus)
        }
    }

    private fun limiter(properties: ClientErrorProperties = props) = ClientErrorRateLimiter(redis, properties)

    @Test
    fun `a batch is charged whole, to the caller and to everybody, over one minute`() {
        assertThat(limiter().allow("u:7", 3)).isTrue()

        assertThat(counts).containsEntry("clienterror:rate:u:7", 3L).containsEntry("clienterror:rate:global", 3L)
        assertThat(windows).containsOnly(Duration.ofMinutes(1))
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
        stubWindowCounter(redis) { throw RedisConnectionFailureException("down") }

        assertThat(limiter().allow("u:7", 1)).isTrue()
    }
}
