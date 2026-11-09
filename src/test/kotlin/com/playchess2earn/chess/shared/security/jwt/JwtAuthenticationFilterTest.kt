package com.playchess2earn.chess.shared.security.jwt

import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.copy
import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder

/**
 * What the HTTP filter makes of a Bearer token whose account was closed
 * (EG-540): an anonymous request, exactly as for a revoked session's token. A
 * protected route then answers the entry point's 401 -- never a 500, and
 * nothing to log.
 *
 * Closing an account revokes its sessions (EG-538), so this covers what that
 * cannot: a token that names no session, and any session minted after the
 * closure.
 */
class JwtAuthenticationFilterTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = true)

    private val userRepository = mock(UserRepository::class.java)

    private val jwtProvider =
        JwtProvider(
            JwtProperties(secretKey = "k".repeat(64), accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
            userRepository,
        )

    private val filter = JwtAuthenticationFilter(jwtProvider, mock(TokenDenylistService::class.java))

    @AfterEach
    fun clearContext() = SecurityContextHolder.clearContext()

    @Test
    fun `an open account's token runs the request as its user`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user)

        val seen = through(accessToken())

        assertThat(seen.userId).isEqualTo(7L)
        assertThat(seen.sessionId).isEqualTo(SESSION)
    }

    @Test
    fun `a closed account's token leaves the request anonymous, and the chain still runs`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user.copy(enabled = false))

        val seen = through(accessToken())

        assertThat(seen.reached).isTrue()
        assertThat(seen.userId).isNull()
        assertThat(seen.sessionId).isNull()
    }

    /** A refresh token proves nothing about who is calling; only `/auth/token` takes one (EG-693). */
    @Test
    fun `a refresh token as the Bearer leaves the request anonymous, and the chain still runs`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user)

        val seen = through(jwtProvider.createRefreshToken(SESSION))

        assertThat(seen.reached).isTrue()
        assertThat(seen.userId).isNull()
        assertThat(seen.sessionId).isNull()
    }

    private fun accessToken(): String {
        val principal = UserPrincipal(user)

        return jwtProvider.createAccessToken(UsernamePasswordAuthenticationToken(principal, "", principal.authorities), SESSION)
    }

    /** What the rest of the chain sees of a request carrying [token]. */
    private fun through(token: String): Seen {
        var seen = Seen(reached = false, userId = null, sessionId = null)

        val request = MockHttpServletRequest("GET", "/user/@me").apply { addHeader("Authorization", "Bearer $token") }

        filter.doFilter(
            request,
            MockHttpServletResponse(),
            FilterChain { chained, _ ->
                seen =
                    Seen(
                        reached = true,
                        userId = (SecurityContextHolder.getContext().authentication?.principal as? UserPrincipal)?.id,
                        sessionId = chained.getAttribute(JwtAuthenticationFilter.CURRENT_SESSION_ID_ATTRIBUTE) as? String,
                    )
            },
        )

        return seen
    }

    private data class Seen(
        val reached: Boolean,
        val userId: Long?,
        val sessionId: String?,
    )

    private companion object {
        const val SESSION = "5b0c6a8e-1f7e-4b8e-9d55-1d2f3c4b5a69"
    }
}
