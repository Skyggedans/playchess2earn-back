package com.playchess2earn.chess.onboarding

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ValueOperations

class LichessLinkServiceTest {
    private val lichessClient = mock(LichessClient::class.java)
    private val linkedAccountRepository = mock(LinkedChessAccountRepository::class.java)
    private val userService = mock(UserService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val valueOps = mock(ValueOperations::class.java) as ValueOperations<String, Any>

    private val objectMapper = jacksonObjectMapper()

    private val service =
        LichessLinkService(
            lichessClient,
            linkedAccountRepository,
            userService,
            redisTemplate,
            objectMapper,
            LichessProperties(allowedRedirectUris = listOf("https://app.example.com/auth.html")),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1, email = "u1@example.com", nickname = "u1", roles = listOf(UserRole.USER))

    private val pkceJson =
        """{"userId":1,"codeVerifier":"ver","redirectUri":"https://app.example.com/auth.html"}"""

    private fun stubValidState() {
        given(redisTemplate.opsForValue()).willReturn(valueOps)
        given(valueOps.get("onboarding:lichess:pkce:st")).willReturn(pkceJson)
        given(lichessClient.exchangeToken("code", "ver", "https://app.example.com/auth.html"))
            .willReturn(LichessToken(accessToken = "tok"))
        given(lichessClient.account("tok")).willReturn(
            LichessAccount(
                username = "magnus",
                perfs = LichessPerfs(blitz = LichessPerf(games = 100, rating = 2400)),
            ),
        )
    }

    @Test
    fun completeVerifiesTheAccountAndSeedsThePreview() {
        stubValidState()
        given(linkedAccountRepository.save(nn(org.mockito.Mockito.any(LinkedChessAccount::class.java))))
            .willAnswer { it.arguments[0] }

        val result = service.complete(user, "code", "st")

        assertThat(result.username).isEqualTo("magnus")
        assertThat(result.verified).isTrue()
        assertThat(result.platform).isEqualTo("LICHESS")
        // lichess blitz 2400, offset -50, round to 25 -> 2350.
        assertThat(result.seedPreview).isEqualTo(2350)

        verify(userService).linkLichess(user, "magnus")
        verify(redisTemplate).delete("onboarding:lichess:pkce:st")
    }

    @Test
    fun completeRejectsAnIdentityAlreadyLinkedToAnotherPlayer() {
        stubValidState()
        given(
            linkedAccountRepository.existsByPlatformAndExternalUsernameIgnoreCaseAndStatusAndUserIdNot(
                LinkedPlatform.LICHESS,
                "magnus",
                LinkStatus.VERIFIED,
                1L,
            ),
        ).willReturn(true)

        assertThatThrownBy { service.complete(user, "code", "st") }.isInstanceOf(ApiException::class.java)
    }

    @Test
    fun completeRejectsAnExpiredOrUnknownState() {
        given(redisTemplate.opsForValue()).willReturn(valueOps)
        given(valueOps.get("onboarding:lichess:pkce:st")).willReturn(null)

        assertThatThrownBy { service.complete(user, "code", "st") }.isInstanceOf(ApiException::class.java)
    }
}
