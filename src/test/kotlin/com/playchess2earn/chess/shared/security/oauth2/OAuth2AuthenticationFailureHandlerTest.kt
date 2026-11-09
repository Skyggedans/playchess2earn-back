package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.shared.security.DeviceAuthProperties
import java.util.Base64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error


class OAuth2AuthenticationFailureHandlerTest {

    private val deviceAuthProps = DeviceAuthProperties(
        redirectUris = mapOf(
            "desktop" to DeviceAuthProperties.RedirectUri(endpoint = "http://localhost:38321/auth"),
            "web" to DeviceAuthProperties.RedirectUri(endpoint = "https://playchess2earn.com/auth.html", isDefault = true),
        ),
        allowedOrigins = listOf("http://localhost:8091", "https://playchess2earn.com"),
    )

    private val handler = OAuth2AuthenticationFailureHandler(OAuth2RedirectTargetResolver(deviceAuthProps))

    private fun callback(state: String?) = MockHttpServletRequest("GET", "/login/oauth2/code/google").apply {
        state?.let { setParameter("state", it) }
    }

    private fun dynamic(redirectUri: String) =
        GoogleOAuthResolver.DYNAMIC_PREFIX + Base64.getUrlEncoder().encodeToString(redirectUri.toByteArray())

    private fun refused(code: String) =
        OAuth2AuthenticationException(OAuth2Error(code, "Human copy that must never reach the URL", null))

    @Test
    fun `a refusal goes back to the named device with only its code`() {
        val response = MockHttpServletResponse()

        handler.onAuthenticationFailure(callback("web"), response, refused(OAuth2RefusalCodes.EMAIL_NOT_VERIFIED))

        assertThat(response.status).isEqualTo(302)
        assertThat(response.redirectedUrl).isEqualTo("https://playchess2earn.com/auth.html?error=EMAIL_NOT_VERIFIED")
    }

    @Test
    fun `no state falls back to the default device`() {
        val response = MockHttpServletResponse()

        handler.onAuthenticationFailure(callback(null), response, refused(OAuth2RefusalCodes.ACCOUNT_DISABLED))

        assertThat(response.redirectedUrl).isEqualTo("https://playchess2earn.com/auth.html?error=ACCOUNT_DISABLED")
    }

    @Test
    fun `a dynamic state on an allowed origin goes back where it came from`() {
        val response = MockHttpServletResponse()

        handler.onAuthenticationFailure(
            callback(dynamic("http://localhost:8091/auth.html")),
            response,
            refused(OAuth2RefusalCodes.EMAIL_NOT_VERIFIED),
        )

        assertThat(response.redirectedUrl).isEqualTo("http://localhost:8091/auth.html?error=EMAIL_NOT_VERIFIED")
    }

    @Test
    fun `a dynamic state on a disallowed origin is a 400, not a redirect`() {
        // There is nowhere safe to send the browser: following the state would
        // let anyone craft a callback that lands users on their own site.
        val response = MockHttpServletResponse()

        handler.onAuthenticationFailure(
            callback(dynamic("https://evil.example/auth.html")),
            response,
            refused(OAuth2RefusalCodes.EMAIL_NOT_VERIFIED),
        )

        assertThat(response.status).isEqualTo(400)
        assertThat(response.redirectedUrl).isNull()
    }

    @Test
    fun `anything Spring refused that is not an OAuth2 error is reported as OAUTH_FAILED`() {
        val response = MockHttpServletResponse()

        handler.onAuthenticationFailure(callback("web"), response, BadCredentialsException("bad"))

        assertThat(response.redirectedUrl).isEqualTo("https://playchess2earn.com/auth.html?error=OAUTH_FAILED")
    }
}
