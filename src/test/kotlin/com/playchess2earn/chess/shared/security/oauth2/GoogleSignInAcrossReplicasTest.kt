package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.security.DeviceAuthProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.AuthProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.servlet.http.Cookie
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.ProviderManager
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService
import org.springframework.security.oauth2.client.authentication.OAuth2LoginAuthenticationProvider
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.web.util.UriComponentsBuilder
import java.util.Date

/**
 * EG-521 through Spring's own filters: the redirect to Google answered by
 * one replica, Google's callback by the other, each with its own repository
 * on one Redis -- what Traefik does when the affinity cookie is missing, and
 * what a deploy does between the two legs.
 *
 * Google itself is the only stand-in: its token endpoint and user info
 * answer from here. The resolver, the success and the failure handler are
 * the application's.
 */
class GoogleSignInAcrossReplicasTest : RedisTest() {
    private val google =
        CommonOAuth2Provider.GOOGLE
            .getBuilder("google")
            .clientId("client-id")
            .clientSecret("client-secret")
            .scope("email", "profile")
            .build()

    private val registrations = InMemoryClientRegistrationRepository(google)

    private val deviceAuthProps =
        DeviceAuthProperties(
            redirectUris =
                mapOf(
                    "web" to DeviceAuthProperties.RedirectUri(endpoint = "https://playchess2earn.com/auth.html", isDefault = true),
                ),
            allowedOrigins = listOf("http://localhost:8091", "https://playchess2earn.com"),
        )

    private val user =
        User(
            id = 7,
            email = "alex@x.com",
            nickname = "alex",
            provider = AuthProvider.GOOGLE,
            roles = listOf(UserRole.USER),
            enabled = true,
            emailConfirmedAt = Date(),
        )

    /** Every code exchange Google's token endpoint was asked for. */
    private val exchanges = mutableListOf<OAuth2AuthorizationCodeGrantRequest>()

    private val tokenEndpoint =
        OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> { grant ->
            exchanges += grant

            OAuth2AccessTokenResponse
                .withToken("google-access-token")
                .tokenType(OAuth2AccessToken.TokenType.BEARER)
                .expiresIn(3600)
                .build()
        }

    private val userInfo = OAuth2UserService<OAuth2UserRequest, OAuth2User> { UserPrincipal(user, mapOf("sub" to "1234567890")) }

    private val sessionService = mock(SessionService::class.java) { "session-1" }

    private val jwtProvider =
        mock(JwtProvider::class.java) { invocation ->
            when (invocation.method.name) {
                "createAccessToken" -> "access"
                "createRefreshToken" -> "refresh"
                else -> null
            }
        }

    /** Replica A answers `/oauth2/authorization/google`. */
    private val replicaA =
        OAuth2AuthorizationRequestRedirectFilter(GoogleOAuthResolver(deviceAuthProps, registrations)).apply {
            setAuthorizationRequestRepository(RedisOAuth2AuthorizationRequestRepository(stringRedisTemplate))
        }

    /** Replica B answers Google's callback. */
    private val replicaB =
        OAuth2LoginAuthenticationFilter(registrations, InMemoryOAuth2AuthorizedClientService(registrations)).apply {
            setAuthorizationRequestRepository(RedisOAuth2AuthorizationRequestRepository(stringRedisTemplate))
            setAuthenticationManager(ProviderManager(OAuth2LoginAuthenticationProvider(tokenEndpoint, userInfo)))
            setAuthenticationSuccessHandler(
                OAuth2AuthenticationSuccessHandler(OAuth2RedirectTargetResolver(deviceAuthProps), jwtProvider, sessionService),
            )
            setAuthenticationFailureHandler(OAuth2AuthenticationFailureHandler(OAuth2RedirectTargetResolver(deviceAuthProps)))
            afterPropertiesSet()
        }

    /**
     * A browser: it keeps the cookies a response sets, and sends each back
     * only under its path.
     */
    private class Browser {
        private val jar = mutableMapOf<String, Cookie>()

        fun get(url: String): MockHttpServletRequest {
            val uri = UriComponentsBuilder.fromUriString(url).build()
            val path = uri.path!!
            val sent = jar.values.filter { path.startsWith(it.path ?: "/") }

            return MockHttpServletRequest("GET", path).apply {
                servletPath = path
                queryString = uri.query
                uri.queryParams.forEach { (name, values) ->
                    values.forEach { addParameter(name, java.net.URLDecoder.decode(it, Charsets.UTF_8)) }
                }

                if (sent.isNotEmpty()) setCookies(*sent.toTypedArray())
            }
        }

        fun keep(response: MockHttpServletResponse) {
            response.cookies.forEach { if (it.maxAge == 0) jar.remove(it.name) else jar[it.name] = it }
        }
    }

    private class Leg(
        val request: MockHttpServletRequest,
        val response: MockHttpServletResponse,
    )

    /** The browser asks [replicaA] to start a sign-in; answered with a redirect to Google. */
    private fun startOnA(
        browser: Browser,
        query: String,
    ): Leg {
        val request = browser.get("http://localhost/oauth2/authorization/google?$query")
        val response = MockHttpServletResponse()

        replicaA.doFilter(request, response, MockFilterChain())
        browser.keep(response)

        return Leg(request, response)
    }

    /** Google sends [browser] back with a code for the state it was given; [replicaB] answers. */
    private fun callbackOnB(
        browser: Browser,
        state: String,
    ): Leg {
        val request =
            browser.get(
                UriComponentsBuilder
                    .fromUriString("http://localhost/login/oauth2/code/google")
                    .queryParam("code", "code-from-google")
                    .queryParam("state", state)
                    .encode()
                    .build()
                    .toUriString(),
            )
        val response = MockHttpServletResponse()

        replicaB.doFilter(request, response, MockFilterChain())
        browser.keep(response)

        return Leg(request, response)
    }

    private fun stateOf(redirectToGoogle: String): String =
        UriComponentsBuilder
            .fromUriString(redirectToGoogle)
            .build()
            .queryParams
            .getFirst("state")!!
            .let { java.net.URLDecoder.decode(it, Charsets.UTF_8) }

    @AfterEach
    fun forgetTheSignIn() {
        SecurityContextHolder.clearContext()
    }

    @Test
    fun `a Google sign-in started on one replica finishes on the other`() {
        val browser = Browser()

        val start = startOnA(browser, "device=web")
        val finish = callbackOnB(browser, stateOf(start.response.redirectedUrl!!))

        assertThat(finish.response.redirectedUrl)
            .isEqualTo("https://playchess2earn.com/auth.html?accessToken=access&refreshToken=refresh")
    }

    @Test
    fun `the app's own redirect_uri survives the trip, and Google is asked for exactly the request it was sent`() {
        val browser = Browser()

        val start = startOnA(browser, "redirect_uri=http://localhost:8091/auth.html")
        val finish = callbackOnB(browser, stateOf(start.response.redirectedUrl!!))

        assertThat(finish.response.redirectedUrl)
            .isEqualTo("http://localhost:8091/auth.html?accessToken=access&refreshToken=refresh")
        assertThat(
            exchanges
                .single()
                .authorizationExchange.authorizationRequest.authorizationRequestUri,
        ).isEqualTo(start.response.redirectedUrl)
    }

    @Test
    fun `neither leg opens an HTTP session`() {
        val browser = Browser()

        val start = startOnA(browser, "device=web")
        val finish = callbackOnB(browser, stateOf(start.response.redirectedUrl!!))

        assertThat(start.request.getSession(false)).isNull()
        assertThat(finish.request.getSession(false)).isNull()
    }

    /**
     * Login CSRF while the victim is at Google: the attacker starts a
     * sign-in of their own, takes Google's code for their own account, and
     * sends the victim their callback. The victim's cookie must not let that
     * code in, and the victim's own sign-in must still finish.
     */
    @Test
    fun `another sign-in's callback does not finish in a browser with its own sign-in under way`() {
        val victim = Browser()
        val attacker = Browser()

        val victimsStart = startOnA(victim, "device=web")
        val attackersStart = startOnA(attacker, "device=web")
        val planted = callbackOnB(victim, stateOf(attackersStart.response.redirectedUrl!!))

        assertThat(planted.response.redirectedUrl)
            .isEqualTo("https://playchess2earn.com/auth.html?error=authorization_request_not_found")
        assertThat(exchanges).isEmpty()

        val own = callbackOnB(victim, stateOf(victimsStart.response.redirectedUrl!!))

        assertThat(own.response.redirectedUrl)
            .isEqualTo("https://playchess2earn.com/auth.html?accessToken=access&refreshToken=refresh")
    }

    @Test
    fun `a callback in a browser that never started the sign-in is sent back without reaching Google`() {
        val attacker = Browser()
        val victim = Browser()

        val start = startOnA(attacker, "device=web")
        val finish = callbackOnB(victim, stateOf(start.response.redirectedUrl!!))

        assertThat(finish.response.redirectedUrl)
            .isEqualTo("https://playchess2earn.com/auth.html?error=authorization_request_not_found")
        assertThat(exchanges).isEmpty()
    }
}
