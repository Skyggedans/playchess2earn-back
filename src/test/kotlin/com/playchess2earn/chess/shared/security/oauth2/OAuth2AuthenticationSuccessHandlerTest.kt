package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.DeviceAuthProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.AuthProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import java.util.Base64
import java.util.Date
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken


class OAuth2AuthenticationSuccessHandlerTest {

    private val deviceAuthProps = DeviceAuthProperties(
        redirectUris = mapOf(
            "web" to DeviceAuthProperties.RedirectUri(endpoint = "https://playchess2earn.com/auth.html", isDefault = true),
            "desktop" to DeviceAuthProperties.RedirectUri(endpoint = "http://localhost:38321/auth", tokensInQuery = true),
        ),
        allowedOrigins = listOf("http://localhost:8091", "https://playchess2earn.com"),
    )

    private val jwtProvider = mock(JwtProvider::class.java)
    private val sessionService = mock(SessionService::class.java)

    private val handler = OAuth2AuthenticationSuccessHandler(
        OAuth2RedirectTargetResolver(deviceAuthProps),
        jwtProvider,
        sessionService,
    )

    private val user = User(
        id = 7,
        email = "alex@x.com",
        nickname = "alex",
        provider = AuthProvider.GOOGLE,
        roles = listOf(UserRole.USER),
        enabled = true,
        emailConfirmedAt = Date(),
    )

    private val authentication: Authentication =
        OAuth2AuthenticationToken(UserPrincipal(user, mapOf("sub" to "1234567890")), emptyList(), "google")

    private fun callback(state: String) = MockHttpServletRequest("GET", "/login/oauth2/code/google").apply {
        setParameter("state", state)
    }

    private fun dynamic(redirectUri: String) =
        GoogleOAuthResolver.DYNAMIC_PREFIX + Base64.getUrlEncoder().encodeToString(redirectUri.toByteArray())

    @Test
    fun `a signed-in user is sent to the named device with a fresh token pair`() {
        val request = callback("web")
        val response = MockHttpServletResponse()

        given(sessionService.create(7, request)).willReturn("session-1")
        given(jwtProvider.createAccessToken(authentication, "session-1")).willReturn("access")
        given(jwtProvider.createRefreshToken("session-1")).willReturn("refresh")

        handler.onAuthenticationSuccess(request, response, authentication)

        assertThat(response.status).isEqualTo(302)
        assertThat(response.redirectedUrl)
            .isEqualTo("https://playchess2earn.com/auth.html#accessToken=access&refreshToken=refresh")
    }

    /**
     * In the fragment (EG-694): a fragment never reaches a server, so the
     * tokens stay out of the app host's access log and out of any Referer the
     * callback page sends.
     */
    @Test
    fun `the tokens travel in the fragment, never in the query`() {
        val request = callback("web")
        val response = MockHttpServletResponse()

        given(sessionService.create(7, request)).willReturn("session-1")
        given(jwtProvider.createAccessToken(authentication, "session-1")).willReturn("access")
        given(jwtProvider.createRefreshToken("session-1")).willReturn("refresh")

        handler.onAuthenticationSuccess(request, response, authentication)

        assertThat(java.net.URI(response.redirectedUrl!!).rawQuery).isNull()
    }

    /** The desktop app listens on loopback, and its listener never sees a fragment. */
    @Test
    fun `a device whose listener cannot see a fragment still gets the query`() {
        val request = callback("desktop")
        val response = MockHttpServletResponse()

        given(sessionService.create(7, request)).willReturn("session-1")
        given(jwtProvider.createAccessToken(authentication, "session-1")).willReturn("access")
        given(jwtProvider.createRefreshToken("session-1")).willReturn("refresh")

        handler.onAuthenticationSuccess(request, response, authentication)

        assertThat(response.redirectedUrl).isEqualTo("http://localhost:38321/auth?accessToken=access&refreshToken=refresh")
    }

    /**
     * The session service refuses a closed account (EG-540). Google's own check
     * comes first (`CustomOAuth2UserService`), so this is the backstop, and it
     * must still not leave the filter chain as a 500 on the API host: the popup
     * goes back to the app with the code the failure handler would have sent.
     */
    @Test
    fun `a session refused to a closed account sends the popup back with ACCOUNT_DISABLED, and no tokens`() {
        val request = callback("web")
        val response = MockHttpServletResponse()

        given(sessionService.create(7, request))
            .willThrow(CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.ACCOUNT_DISABLED, "This account has been closed"))

        handler.onAuthenticationSuccess(request, response, authentication)

        assertThat(response.status).isEqualTo(302)
        assertThat(response.redirectedUrl).isEqualTo("https://playchess2earn.com/auth.html?error=ACCOUNT_DISABLED")
        verifyNoInteractions(jwtProvider)
    }

    @Test
    fun `a dynamic state on a disallowed origin is a 400, and no session is minted`() {
        // Used to throw ApiException from inside the filter chain -- a 500 --
        // after the session row had already been written.
        val response = MockHttpServletResponse()

        handler.onAuthenticationSuccess(callback(dynamic("https://evil.example/auth.html")), response, authentication)

        assertThat(response.status).isEqualTo(400)
        assertThat(response.redirectedUrl).isNull()
        verifyNoInteractions(sessionService)
    }
}
