package com.playchess2earn.chess.user

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationFilter
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.springframework.http.MediaType
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.util.Date

/**
 * Signing out ends the auth session the caller's tokens name (EG-538). It
 * used to end nothing: the client forgot its tokens, and whoever had copied
 * them kept a session that worked for as long as the refresh token lasted.
 *
 * A session is named by a token that is still good: correctly signed and not
 * expired. That is the access token the filter let through, or the access or
 * refresh token in the body. An expired token names nothing: without a live
 * refresh token it can do nothing any more, and honouring it would let
 * anybody holding an old leaked access token sign its owner out.
 *
 * The answer is 204 whatever the tokens were, so the client never meets a 401
 * here and has no reason to refresh around a sign-out.
 */
class AuthControllerLogoutTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = true)

    private val jwtProvider =
        JwtProvider(
            JwtProperties(secretKey = "k".repeat(64), accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
            mock(UserRepository::class.java),
        )

    private val sessionService = mock(SessionService::class.java)

    private val mvc: MockMvc =
        MockMvcBuilders
            .standaloneSetup(
                AuthController(
                    mock(AuthenticationManager::class.java),
                    mock(UserService::class.java),
                    jwtProvider,
                    sessionService,
                    mock(AuthRateLimiter::class.java),
                ),
            ).build()

    @Test
    fun `the refresh token names its session`() {
        logout(body = """{"refreshToken":"${jwtProvider.createRefreshToken(A)}"}""")

        assertThat(ended()).containsExactly(A)
    }

    @Test
    fun `the access token names its session`() {
        logout(body = """{"accessToken":"${access(A)}"}""")

        assertThat(ended()).containsExactly(A)
    }

    @Test
    fun `the Bearer token the filter let through names its session`() {
        logout(currentSid = A)

        assertThat(ended()).containsExactly(A)
    }

    @Test
    fun `a whole pair, sent with its Bearer too, names its session once`() {
        logout(
            body = """{"accessToken":"${access(A)}","refreshToken":"${jwtProvider.createRefreshToken(A)}"}""",
            currentSid = A,
        )

        assertThat(ended()).containsExactly(A)
    }

    @Test
    fun `tokens of two sessions end both`() {
        logout(body = """{"accessToken":"${access(A)}","refreshToken":"${jwtProvider.createRefreshToken(B)}"}""")

        assertThat(ended()).containsExactlyInAnyOrder(A, B)
    }

    @Test
    fun `an expired token names no session`() {
        logout(body = """{"accessToken":"${expired(A)}","refreshToken":"${expired(B)}"}""")

        assertThat(ended()).isEmpty()
    }

    @Test
    fun `a token signed with another key names no session`() {
        logout(body = """{"accessToken":"${forged(A)}","refreshToken":"${forged(B)}"}""")

        assertThat(ended()).isEmpty()
    }

    @Test
    fun `garbage in place of a token names no session`() {
        logout(body = """{"accessToken":"not-a-jwt","refreshToken":""}""")

        assertThat(ended()).isEmpty()
    }

    @Test
    fun `with no body and no token nothing ends, and the answer is still 204`() {
        logout()

        assertThat(ended()).isEmpty()
    }

    /** Signs out, and insists on the 204 every sign-out gets. */
    private fun logout(
        body: String? = null,
        currentSid: String? = null,
    ) {
        val request =
            post("/auth/logout").apply {
                body?.let { contentType(MediaType.APPLICATION_JSON).content(it) }
                currentSid?.let { requestAttr(JwtAuthenticationFilter.CURRENT_SESSION_ID_ATTRIBUTE, it) }
            }

        mvc.perform(request).andExpect(status().isNoContent)
    }

    /** Every session the controller asked to end, however many times it asked. */
    private fun ended(): List<String> =
        mockingDetails(sessionService)
            .invocations
            .filter { it.method.name == "end" }
            .flatMap {
                @Suppress("UNCHECKED_CAST")
                it.arguments[0] as Collection<String>
            }

    private fun access(sessionId: String): String {
        val principal = UserPrincipal(user)

        return jwtProvider.createAccessToken(
            UsernamePasswordAuthenticationToken(principal, "", principal.authorities),
            sessionId,
        )
    }

    private fun expired(sessionId: String): String =
        Jwts
            .builder()
            .signWith(jwtProvider.key, Jwts.SIG.HS512)
            .subject(user.email)
            .claim(JwtProvider.SESSION_ID_CLAIM, sessionId)
            .issuedAt(Date(System.currentTimeMillis() - 2 * HOUR))
            .expiration(Date(System.currentTimeMillis() - HOUR))
            .compact()

    private fun forged(sessionId: String): String =
        Jwts
            .builder()
            .signWith(Keys.hmacShaKeyFor("x".repeat(64).toByteArray()), Jwts.SIG.HS512)
            .subject(user.email)
            .claim(JwtProvider.SESSION_ID_CLAIM, sessionId)
            .expiration(Date(System.currentTimeMillis() + HOUR))
            .compact()

    private companion object {
        const val A = "5b0c6a8e-1f7e-4b8e-9d55-1d2f3c4b5a69"
        const val B = "0f1e2d3c-4b5a-4968-8776-655443322110"
        const val HOUR = 60 * 60 * 1000L
    }
}
