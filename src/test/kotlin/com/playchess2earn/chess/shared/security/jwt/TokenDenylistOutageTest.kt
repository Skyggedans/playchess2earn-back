package com.playchess2earn.chess.shared.security.jwt

import com.playchess2earn.chess.shared.security.JwtProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.RedisTemplate
import java.io.File

/**
 * A Redis that stops answering does not take the API with it (EG-714).
 *
 * The denylist is asked on every signed-in request. With no command timeout
 * Lettuce waited a minute per request on a hung Redis, and a dead one turned
 * every request into a 500. The durable revoke -- the session row's flag --
 * still stops a revoked device at its next refresh, so failing open here costs
 * one access token's lifetime at most, not the site.
 */
class TokenDenylistOutageTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val denylist =
        TokenDenylistService(
            redisTemplate,
            JwtProperties(secretKey = "k".repeat(64), accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
        )

    @Test
    fun `a Redis that cannot be reached revokes nothing, and the request goes on`() {
        given(redisTemplate.hasKey(anyString())).willThrow(RedisConnectionFailureException("down"))

        assertThat(denylist.isRevoked("5b0c6a8e-1f7e-4b8e-9d55-1d2f3c4b5a69")).isFalse()
    }

    @Test
    fun `the Redis client gives up on a command and a connection within seconds`() {
        val redis =
            File("src/main/resources/application.yml")
                .readLines()
                .dropWhile { it.trim() != "redis:" }
                .takeWhile { it.isBlank() || it.startsWith("      ") || it.trim() == "redis:" }
                .joinToString("\n")

        assertThat(redis).contains("timeout: \${SPRING_DATA_REDIS_TIMEOUT:2s}")
        assertThat(redis).contains("connect-timeout: \${SPRING_DATA_REDIS_CONNECT_TIMEOUT:2s}")
    }
}
