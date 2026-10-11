package com.playchess2earn.chess.chat

import com.playchess2earn.chess.shared.redis.stubWindowCounter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration

/**
 * Flood control, against a Redis that behaves like Redis.
 *
 * `setIfAbsent` is answered from a real set rather than stubbed per call, so
 * the keying is exercised for what it is: the same key twice must collide and
 * two different keys must not. Stubbing a bare `true`/`false` would pass
 * whether or not the user id were in the key at all.
 */
class ChatRateLimiterTest {
    private val redis = mock(StringRedisTemplate::class.java)

    @Suppress("UNCHECKED_CAST")
    private val values = mock(ValueOperations::class.java) as ValueOperations<String, String>

    private val props = ChatLimitsProperties()

    /** Keys currently held, i.e. an unexpired SET NX. */
    private val held = mutableSetOf<String>()

    /** What the window counter answers next. */
    private var count = 1L

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        given(redis.opsForValue()).willReturn(values)

        stubWindowCounter(redis) { count }

        given(
            values.setIfAbsent(nn(anyString()), nn(anyString()), nn(any(Duration::class.java))),
        ).willAnswer { invocation -> held.add(invocation.getArgument(0)) }
    }

    private fun limiter(properties: ChatLimitsProperties = props) = ChatRateLimiter(redis, properties)

    @Test
    fun `a message inside the window is allowed`() {
        assertThat(limiter().check(7, "hello")).isEqualTo(ChatRateVerdict.ALLOWED)
    }

    @Test
    fun `the last message of the budget still passes`() {
        count = props.messagesPerWindow.toLong()

        assertThat(limiter().check(7, "hello")).isEqualTo(ChatRateVerdict.ALLOWED)
    }

    @Test
    fun `a message past the window budget is refused`() {
        count = props.messagesPerWindow + 1L

        assertThat(limiter().check(7, "hello")).isEqualTo(ChatRateVerdict.TOO_MANY)
    }

    @Test
    fun `a burst inside the window is refused on the interval floor`() {
        // The ten-second budget is intact — this is the second of five — but the
        // two arrived in the same breath, which reads as a flood.
        val limiter = limiter()

        assertThat(limiter.check(7, "hello")).isEqualTo(ChatRateVerdict.ALLOWED)

        count = 2

        assertThat(limiter.check(7, "something else")).isEqualTo(ChatRateVerdict.TOO_FAST)
    }

    @Test
    fun `the same text again is suppressed as a duplicate`() {
        val limiter = limiter()

        assertThat(limiter.check(7, "hello")).isEqualTo(ChatRateVerdict.ALLOWED)

        // Let the interval lapse so the duplicate check is what answers.
        held.remove("chat:last:7")
        count = 2

        assertThat(limiter.check(7, "hello")).isEqualTo(ChatRateVerdict.DUPLICATE)
    }

    @Test
    fun `one person's repeat is not another person's`() {
        // Two people saying "good game" at the same moment are two messages.
        // This passes only because the user id is in the duplicate key.
        val limiter = limiter()

        assertThat(limiter.check(7, "good game")).isEqualTo(ChatRateVerdict.ALLOWED)
        assertThat(limiter.check(8, "good game")).isEqualTo(ChatRateVerdict.ALLOWED)
    }

    @Test
    fun `the budget is per user, not shared`() {
        // Keys carry the id, so one flooder cannot spend somebody else's budget.
        val limiter = limiter()

        assertThat(limiter.check(7, "a")).isEqualTo(ChatRateVerdict.ALLOWED)
        assertThat(limiter.check(8, "b")).isEqualTo(ChatRateVerdict.ALLOWED)

        assertThat(held).contains("chat:last:7", "chat:last:8")
    }

    @Test
    fun `it fails open when Redis cannot answer`() {
        // THE test. A cache outage must not silence chat — the opposite trade
        // to the one a payout path would make.
        stubWindowCounter(redis) { throw RedisConnectionFailureException("down") }

        assertThat(limiter().check(7, "hello")).isEqualTo(ChatRateVerdict.ALLOWED)
        assertThat(limiter().checkReport(7)).isTrue()
    }

    @Test
    fun `the kill switch turns every limit off without touching Redis`() {
        val limiter = limiter(props.copy(enabled = false))

        assertThat(limiter.check(7, "hello")).isEqualTo(ChatRateVerdict.ALLOWED)
        assertThat(limiter.checkReport(7)).isTrue()

        verifyNoInteractions(redis)
    }

    @Test
    fun `reports have their own budget, separate from messages`() {
        // Reporting three people after one nasty exchange is normal and must
        // not cost somebody their voice.
        count = props.reportsPerHour.toLong()
        assertThat(limiter().checkReport(7)).isTrue()

        count = props.reportsPerHour + 1L
        assertThat(limiter().checkReport(7)).isFalse()
    }
}
