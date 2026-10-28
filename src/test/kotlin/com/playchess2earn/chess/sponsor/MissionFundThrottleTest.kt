package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.mockito.ArgumentMatchers
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration

/**
 * One FUND frame per mission per window (EG-626).
 *
 * `SET NX PX` is the whole mechanism: the first caller in a window writes the
 * key and may send, everybody else finds it there and does not. Redis rather
 * than a field, because the window has to hold across replicas — otherwise a
 * mission with ten thousand holders sends ten thousand frames per replica per
 * promise.
 */
class MissionFundThrottleTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOperations = mock(ValueOperations::class.java) as ValueOperations<String, Any>

    private val throttle = MissionFundThrottle(redisTemplate, SponsorProperties())

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        given(redisTemplate.opsForValue()).willReturn(valueOperations)
    }

    @Test
    fun `the first caller in a window may send, under the mission's own key`() {
        given(
            valueOperations.setIfAbsent(
                nn(ArgumentMatchers.anyString()),
                nn(ArgumentMatchers.any()),
                nn(ArgumentMatchers.any(Duration::class.java)),
            ),
        ).willReturn(true)

        assertThat(throttle.isWindowOpen(42L)).isTrue()

        org.mockito.Mockito.verify(valueOperations).setIfAbsent(
            "sponsor:mission:fund:42",
            "1",
            Duration.ofSeconds(10),
        )
    }

    @Test
    fun `a caller that finds the key already there does not send`() {
        given(
            valueOperations.setIfAbsent(
                nn(ArgumentMatchers.anyString()),
                nn(ArgumentMatchers.any()),
                nn(ArgumentMatchers.any(Duration::class.java)),
            ),
        ).willReturn(false)

        assertThat(throttle.isWindowOpen(42L)).isFalse()
    }

    @Test
    fun `a window kept apart per mission`() {
        given(
            valueOperations.setIfAbsent(
                nn(ArgumentMatchers.anyString()),
                nn(ArgumentMatchers.any()),
                nn(ArgumentMatchers.any(Duration::class.java)),
            ),
        ).willReturn(true)

        throttle.isWindowOpen(7L)

        org.mockito.Mockito.verify(valueOperations).setIfAbsent(
            "sponsor:mission:fund:7",
            "1",
            Duration.ofSeconds(10),
        )
    }

    @Test
    fun `a Redis that cannot answer lets the frame through`() {
        // Fail open: the frames are what the meter in front of a player is
        // made of, and losing them to an infrastructure fault would be a
        // worse outcome than the load this exists to cap.
        given(
            valueOperations.setIfAbsent(
                nn(ArgumentMatchers.anyString()),
                nn(ArgumentMatchers.any()),
                nn(ArgumentMatchers.any(Duration::class.java)),
            ),
        ).willThrow(RedisConnectionFailureException("down"))

        assertThat(throttle.isWindowOpen(42L)).isTrue()
    }

    @Test
    fun `a Redis that answers nothing lets the frame through`() {
        given(
            valueOperations.setIfAbsent(
                nn(ArgumentMatchers.anyString()),
                nn(ArgumentMatchers.any()),
                nn(ArgumentMatchers.any(Duration::class.java)),
            ),
        ).willReturn(null)

        assertThat(throttle.isWindowOpen(42L)).isTrue()
    }
}
