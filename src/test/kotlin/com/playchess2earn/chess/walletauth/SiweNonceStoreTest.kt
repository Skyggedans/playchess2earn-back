package com.playchess2earn.chess.walletauth

import com.playchess2earn.chess.shared.redis.WindowHit
import com.playchess2earn.chess.shared.redis.stubWindowCounter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration


@Suppress("UNCHECKED_CAST")
class SiweNonceStoreTest {

    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val valueOperations = mock(ValueOperations::class.java) as ValueOperations<String, Any>

    private val properties = WalletAuthProperties(
        nonceTtl = Duration.ofMinutes(5),
        nonceRateLimit = 3,
    )

    private val store = SiweNonceStore(redisTemplate, properties)

    private val hits = mutableListOf<WindowHit>()

    init {
        given(redisTemplate.opsForValue()).willReturn(valueOperations)
    }

    @Test
    fun `issues the whole message under a namespaced key with the configured ttl`() {
        store.issue("n1", "the message")

        verify(valueOperations).set("siwe:nonce:n1", "the message", Duration.ofMinutes(5))
    }

    @Test
    fun `consuming returns the message that was issued`() {
        given(valueOperations.getAndDelete("siwe:nonce:n1")).willReturn("the message")

        assertThat(store.consume("n1")).isEqualTo("the message")
    }

    /**
     * GETDEL is what makes a challenge single-use. Used, expired and
     * never-issued all read as null on purpose -- telling them apart would tell
     * a guesser which guess was closer.
     */
    @Test
    fun `a spent or unknown nonce reads as null`() {
        given(valueOperations.getAndDelete("siwe:nonce:gone")).willReturn(null)

        assertThat(store.consume("gone")).isNull()
    }

    @Test
    fun `issues are counted per caller over an hour`() {
        stubWindowCounter(redisTemplate) { hit ->
            hits += hit

            1L
        }

        assertThat(store.allowIssue("1.2.3.4")).isTrue()
        assertThat(hits).containsExactly(WindowHit("siwe:issue:1.2.3.4", Duration.ofHours(1), 1L))
    }

    @Test
    fun `the last issue of the budget still passes`() {
        stubWindowCounter(redisTemplate) { 3L }

        assertThat(store.allowIssue("1.2.3.4")).isTrue()
    }

    @Test
    fun `issuing past the limit is refused`() {
        stubWindowCounter(redisTemplate) { 4L }

        assertThat(store.allowIssue("1.2.3.4")).isFalse()
    }

    /** A Redis hiccup must not lock everyone out of signing in. */
    @Test
    fun `an unusable counter fails open`() {
        stubWindowCounter(redisTemplate) { null }

        assertThat(store.allowIssue("1.2.3.4")).isTrue()
    }
}
