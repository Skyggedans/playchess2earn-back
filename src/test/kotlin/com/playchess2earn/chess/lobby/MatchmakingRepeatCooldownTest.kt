package com.playchess2earn.chess.lobby

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration

/**
 * Keeping two players who just finished a game out of each other's next pairing.
 *
 * The point is not the annoyance of a repeat. Automatic pairing that can seat
 * the same two accounts back to back turns a staked pool into a private channel
 * for moving money between them, and a cooldown makes that cost real time per
 * board without anybody having to be caught first.
 */
class MatchmakingRepeatCooldownTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOps = mock(ValueOperations::class.java) as ValueOperations<String, Any>

    private val store = MatchmakingStore(redisTemplate)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `the repeat cooldown uses its own key prefix`() {
        // Sharing the decline key would silently make both policies
        // max(declineCooldown, repeatPairingCooldown) and couple two things that
        // must stay independently tunable — a decline says "not this opponent
        // right now", a repeat says "you two have just played".
        given(redisTemplate.opsForValue()).willReturn(valueOps)

        store.setCooldown(1L, 2L, Duration.ofSeconds(60))
        store.setRepeatCooldown(1L, 2L, Duration.ofMinutes(20))

        val keys = ArgumentCaptor.forClass(String::class.java)

        org.mockito.Mockito
            .verify(valueOps, org.mockito.Mockito.times(2))
            .set(nn(keys.capture()), nn(any()), nn(any(Duration::class.java)))

        assertThat(keys.allValues).hasSize(2)
        assertThat(keys.allValues.toSet()).hasSize(2)
        assertThat(keys.allValues[0]).startsWith("mm:cooldown:")
        assertThat(keys.allValues[1]).startsWith("mm:repeat:")
    }

    @Test
    fun `the key is symmetric, so it does not matter who was seated white`() {
        given(redisTemplate.opsForValue()).willReturn(valueOps)

        store.setRepeatCooldown(9L, 4L, Duration.ofMinutes(20))
        store.setRepeatCooldown(4L, 9L, Duration.ofMinutes(20))

        val keys = ArgumentCaptor.forClass(String::class.java)

        org.mockito.Mockito
            .verify(valueOps, org.mockito.Mockito.times(2))
            .set(nn(keys.capture()), nn(any()), nn(any(Duration::class.java)))

        assertThat(keys.allValues[0]).isEqualTo(keys.allValues[1])
    }

    @Test
    fun `either cooldown standing keeps the pair apart`() {
        given(redisTemplate.hasKey(anyString())).willAnswer { inv ->
            inv.getArgument<String>(0).startsWith("mm:repeat:")
        }

        // The decline key is absent and the repeat key is present; the pair must
        // still be held apart.
        assertThat(store.onCooldown(1L, 2L)).isFalse()
        assertThat(store.onRepeatCooldown(1L, 2L)).isTrue()
    }

    @Test
    fun `with neither standing the pair may be seated`() {
        given(redisTemplate.hasKey(anyString())).willReturn(false)

        assertThat(store.onCooldown(1L, 2L)).isFalse()
        assertThat(store.onRepeatCooldown(1L, 2L)).isFalse()
    }

    @Test
    fun `a decline alone is still enough on its own`() {
        given(redisTemplate.hasKey(anyString())).willAnswer { inv ->
            inv.getArgument<String>(0).startsWith("mm:cooldown:")
        }

        assertThat(store.onCooldown(1L, 2L)).isTrue()
        assertThat(store.onRepeatCooldown(1L, 2L)).isFalse()
    }

    @Test
    fun `a cooldown of zero is treated as off rather than thrown at Redis`() {
        // Redis rejects a zero or negative expiry outright, so configuring the
        // duration to zero as a way of disabling this would have thrown on the
        // first pairing instead of quietly doing nothing.
        given(redisTemplate.opsForValue()).willReturn(valueOps)

        store.setRepeatCooldown(1L, 2L, Duration.ZERO)
        store.setRepeatCooldown(1L, 2L, Duration.ofMinutes(-5))

        org.mockito.Mockito.verifyNoInteractions(valueOps)
    }

    @Test
    fun `the shipped cooldown is long enough to matter`() {
        // Twenty minutes a board is generous for two people enjoying themselves
        // and useless as a money channel. Pinned so a change is deliberate.
        assertThat(MatchmakingProperties().repeatPairingCooldown).isEqualTo(Duration.ofMinutes(20))
        assertThat(MatchmakingProperties().repeatPairingCooldown)
            .isGreaterThan(MatchmakingProperties().declineCooldown)
    }
}
