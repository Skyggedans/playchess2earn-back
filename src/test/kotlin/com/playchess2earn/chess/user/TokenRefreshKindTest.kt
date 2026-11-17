package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.RotatedSession
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.TokenDto
import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.crypto.password.PasswordEncoder

/**
 * `POST /auth/token` mints a new pair from a refresh token, and from nothing
 * else (EG-693).
 *
 * Both kinds were signed with one key and told apart by nothing, so the check
 * on the "refresh" token -- signed, not expired -- passed an access token as
 * well. A leaked access token, posted as both fields, came back with a
 * seven-day refresh token, and repeating that kept the account open for as
 * long as nobody revoked the session by hand.
 */
class TokenRefreshKindTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = true)

    private val userRepository = mock(UserRepository::class.java)

    private val sessionService = mock(SessionService::class.java)

    private val jwtProvider =
        JwtProvider(
            JwtProperties(secretKey = "k".repeat(64), accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
            userRepository,
        )

    private val service =
        UserService(
            userRepository = userRepository,
            tokenRepository = mock(TokenRepository::class.java),
            passwordEncoder = mock(PasswordEncoder::class.java),
            userMapper = mock(UserMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            fileService = mock(FileService::class.java),
            jwtProvider = jwtProvider,
            userGameStatsProvider = mock(UserGameStatsProvider::class.java),
            userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java),
            sessionService = sessionService,
            accountLockProvider = mock(AccountLockProvider::class.java),
            chatMuteProvider = mock(ChatMuteProvider::class.java),
            responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
            onlinePresenceService = mock(OnlinePresenceService::class.java),
            userOnlineVisibilityProvider = mock(UserOnlineVisibilityProvider::class.java),
            userFriendshipProvider = mock(UserFriendshipProvider::class.java),
            userSeatProvider = UserSeatProvider { false },
            userSponsorProvider = UserSponsorProvider { null },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
        )

    @Test
    fun `a refresh token mints a new pair`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user)
        given(sessionService.rotate(anyLong(), anyString(), anyInt(), nn(any(HttpServletRequest::class.java)))).willReturn(RotatedSession(SESSION, 1))

        val tokens = refresh(TokenDto(accessToken(), jwtProvider.createRefreshToken(SESSION)))

        assertThat(tokens.accessToken).isNotBlank()
        assertThat(tokens.refreshToken).isNotBlank()
    }

    @Test
    fun `an access token in place of the refresh token mints nothing`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user)
        given(sessionService.rotate(anyLong(), anyString(), anyInt(), nn(any(HttpServletRequest::class.java)))).willReturn(RotatedSession(SESSION, 1))

        val leaked = accessToken()

        assertThrows(ApiException::class.java) { refresh(TokenDto(leaked, leaked)) }
        verify(sessionService, never()).rotate(anyLong(), anyString(), anyInt(), nn(any(HttpServletRequest::class.java)))
    }

    // Launders a Mockito matcher (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun refresh(tokens: TokenDto): TokenDto = service.updateRefreshToken(tokens, MockHttpServletRequest())

    private fun accessToken(): String {
        val principal = UserPrincipal(user)

        return jwtProvider.createAccessToken(UsernamePasswordAuthenticationToken(principal, "", principal.authorities), SESSION)
    }

    private companion object {
        const val SESSION = "5b0c6a8e-1f7e-4b8e-9d55-1d2f3c4b5a69"
    }
}
