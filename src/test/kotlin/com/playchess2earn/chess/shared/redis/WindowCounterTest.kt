package com.playchess2earn.chess.shared.redis

import com.playchess2earn.chess.RedisTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.data.redis.core.RedisOperations
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * A counter and its window, written in one Lua call (EG-526).
 *
 * Against a real Redis, through both of the application's templates: no fake
 * runs Lua, and the JSON template would hand a script quoted arguments that
 * INCRBY refuses (RedisEncodingTest).
 */
class WindowCounterTest : RedisTest() {
    @ParameterizedTest
    @MethodSource("templates")
    fun `the first hit counts one and starts the window`(template: Template) {
        assertThat(template.ops.incrementInWindow(KEY, WINDOW)).isEqualTo(1L)

        assertThat(ttlOf(KEY)).isBetween(1L, WINDOW.toMillis())
    }

    @ParameterizedTest
    @MethodSource("templates")
    fun `a hit adds what it is given`(template: Template) {
        assertThat(template.ops.incrementInWindow(KEY, WINDOW, by = 3)).isEqualTo(3L)
        assertThat(template.ops.incrementInWindow(KEY, WINDOW, by = 3)).isEqualTo(6L)
    }

    @ParameterizedTest
    @MethodSource("templates")
    fun `a later hit leaves the window where it was`(template: Template) {
        template.ops.incrementInWindow(KEY, WINDOW)
        stringRedisTemplate.expire(KEY, Duration.ofSeconds(5))

        assertThat(template.ops.incrementInWindow(KEY, WINDOW)).isEqualTo(2L)

        assertThat(ttlOf(KEY)).isBetween(1L, Duration.ofSeconds(5).toMillis())
    }

    @ParameterizedTest
    @MethodSource("templates")
    fun `a counter with no TTL gets the window on its next hit`(template: Template) {
        // What the old INCR-then-EXPIRE left behind when the EXPIRE never came.
        stringRedisTemplate.opsForValue().set(KEY, "41")

        assertThat(template.ops.incrementInWindow(KEY, WINDOW)).isEqualTo(42L)

        assertThat(ttlOf(KEY)).isBetween(1L, WINDOW.toMillis())
    }

    private fun ttlOf(key: String): Long = stringRedisTemplate.getExpire(key, TimeUnit.MILLISECONDS)

    class Template(
        private val name: String,
        val ops: RedisOperations<String, *>,
    ) {
        override fun toString() = name
    }

    companion object {
        private const val KEY = "test:window"
        private val WINDOW: Duration = Duration.ofMinutes(1)

        @JvmStatic
        fun templates(): List<Template> =
            listOf(
                Template("the JSON template", RedisTest.redisTemplate),
                Template("the string template", RedisTest.stringRedisTemplate),
            )
    }
}
