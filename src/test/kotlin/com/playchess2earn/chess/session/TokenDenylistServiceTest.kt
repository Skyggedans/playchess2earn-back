package com.playchess2earn.chess.session

import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration


class TokenDenylistServiceTest {

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate =
        mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOperations =
        mock(ValueOperations::class.java) as ValueOperations<String, Any>

    private val jwtProps = JwtProperties(
        secretKey = "test-secret",
        accessTokenExpireInHours = 24,
        refreshTokenExpireInHours = 168,
    )

    private val service = TokenDenylistService(redisTemplate, jwtProps)

    @Test
    fun `revoke writes a per-session key with the access-token TTL`() {
        given(redisTemplate.opsForValue()).willReturn(valueOperations)

        service.revoke("abc")

        // TTL must be the access-token lifetime (24h), not the 168h refresh window —
        // it only needs to outlive any already-issued access token.
        verify(valueOperations).set("session:revoked:abc", "1", Duration.ofHours(24))
    }

    @Test
    fun `isRevoked reflects key presence`() {
        given(redisTemplate.hasKey("session:revoked:abc")).willReturn(true)
        given(redisTemplate.hasKey("session:revoked:xyz")).willReturn(false)

        assertThat(service.isRevoked("abc")).isTrue()
        assertThat(service.isRevoked("xyz")).isFalse()
    }

    @Test
    fun `a token from before sessions names no session and is never revoked`() {
        assertThat(service.isRevoked(null)).isFalse()

        verifyNoInteractions(redisTemplate)
    }
}
