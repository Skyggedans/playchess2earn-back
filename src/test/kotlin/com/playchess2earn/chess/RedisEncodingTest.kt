package com.playchess2earn.chess

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.data.redis.connection.ReturnType
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.data.redis.serializer.RedisSerializer
import org.springframework.data.redis.serializer.StringRedisSerializer

/**
 * What the application's template actually puts on the wire.
 *
 * Everything that reads Redis through a Lua script depends on it, and none of
 * it is visible from Kotlin: the template's Jackson serializer, with default
 * typing on, quotes every string and wraps a Long in its type. A script that
 * compares a member or calls `tonumber` on an argument sees those bytes, not
 * the value the caller passed.
 */
class RedisEncodingTest : RedisTest() {
    @Test
    fun `a set member written through the template is a JSON string, quotes included`() {
        redisTemplate.opsForSet().add("k", "session-a")

        val members =
            redisTemplate
                .execute { connection -> connection.setCommands().sMembers("k".toByteArray()) }
                .orEmpty()
                .map { String(it) }

        assertThat(members).containsExactly("\"session-a\"")
    }

    @Test
    fun `a Long argument reaches a script as a typed JSON array`() {
        assertThat(asScriptSeesIt(5L)).isEqualTo("[\"java.lang.Long\",5]")
    }

    @Test
    fun `a numeric string argument reaches a script quoted, so tonumber reads nothing`() {
        assertThat(asScriptSeesIt("5")).isEqualTo("\"5\"")

        val parsed = RedisScript.of("if tonumber(ARGV[1]) == nil then return 1 else return 0 end", Long::class.java)

        assertThat(redisTemplate.execute(parsed, emptyList(), "5")).isEqualTo(1L)
    }

    @Test
    fun `only an Int reaches a script bare`() {
        assertThat(asScriptSeesIt(5)).isEqualTo("5")
    }

    @Test
    fun `a string a script returns is read back through Jackson`() {
        // A bare string is not JSON: the template's own execute cannot read it.
        assertThatThrownBy { redisTemplate.execute(RedisScript.of("return 'abc'", String::class.java), emptyList()) }

        // With explicit serializers it comes back as written.
        val raw = StringRedisSerializer()

        assertThat(redisTemplate.execute(RedisScript.of("return ARGV[1]", String::class.java), raw, raw, emptyList(), "abc"))
            .isEqualTo("abc")
    }

    @Suppress("UNCHECKED_CAST")
    private val valueSerializer = redisTemplate.valueSerializer as RedisSerializer<Any>

    /** The bytes the template's value serializer makes of [argument], as a script's ARGV holds them. */
    private fun asScriptSeesIt(argument: Any): String? =
        redisTemplate.execute { connection ->
            connection
                .scriptingCommands()
                .eval<ByteArray>(
                    "return ARGV[1]".toByteArray(),
                    ReturnType.VALUE,
                    0,
                    valueSerializer.serialize(argument)!!,
                )?.let { String(it) }
        }
}
