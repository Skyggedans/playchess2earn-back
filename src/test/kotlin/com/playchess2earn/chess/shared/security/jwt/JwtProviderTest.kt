package com.playchess2earn.chess.shared.security.jwt

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.copy
import io.jsonwebtoken.Jwts
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import java.util.Date

/**
 * Who a token stands for, read back from the account it names (EG-540).
 *
 * A closed account is a soft delete: its row stays with `enabled = false`.
 * The password and Google paths refused it at sign-in, but nothing refused
 * its tokens afterwards. [JwtProvider.getAuthentication] serves the HTTP filter
 * and the WebSocket handshake; [JwtProvider.getAuthenticationExpiredToken]
 * serves the refresh.
 */
class JwtProviderTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = true)

    private val userRepository = mock(UserRepository::class.java)

    private val jwtProvider =
        JwtProvider(
            JwtProperties(secretKey = "k".repeat(64), accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
            userRepository,
        )

    @Test
    fun `an open account's access token authenticates its user`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user)

        assertThat(userIdOf(jwtProvider.getAuthentication(liveAccessToken()))).isEqualTo(7L)
    }

    /** No authentication at all: the filter then leaves the request anonymous, the handshake the socket a guest. */
    @Test
    fun `a closed account's access token authenticates nobody`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user.copy(enabled = false))

        assertThat(jwtProvider.getAuthentication(liveAccessToken())).isNull()
    }

    @Test
    fun `refresh - an open account's expired access token still names its user`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user)

        assertThat(userIdOf(jwtProvider.getAuthenticationExpiredToken(expiredAccessToken()))).isEqualTo(7L)
    }

    /**
     * The password path's answer: 403 ACCOUNT_DISABLED. The client already
     * shows it as "this account is closed", and a failed refresh clears its
     * tokens, whatever the status.
     */
    @Test
    fun `refresh - a closed account's expired access token is refused as closed`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user.copy(enabled = false))

        val ex = assertThrows(CodedApiException::class.java) { jwtProvider.getAuthenticationExpiredToken(expiredAccessToken()) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(ex.code).isEqualTo(ApiErrorCode.ACCOUNT_DISABLED)
    }

    private fun liveAccessToken(): String = accessToken(expiresAt = Date(System.currentTimeMillis() + 60_000))

    private fun expiredAccessToken(): String = accessToken(expiresAt = Date(System.currentTimeMillis() - 60_000))

    private fun accessToken(expiresAt: Date): String =
        Jwts
            .builder()
            .signWith(jwtProvider.key, Jwts.SIG.HS512)
            .subject(user.email)
            .claim(JwtProvider.SESSION_ID_CLAIM, "5b0c6a8e-1f7e-4b8e-9d55-1d2f3c4b5a69")
            .expiration(expiresAt)
            .compact()

    private fun userIdOf(authentication: Authentication?): Long? = (authentication?.principal as? UserPrincipal)?.id
}
