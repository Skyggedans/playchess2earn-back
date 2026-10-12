package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.RedisTest
import jakarta.servlet.http.Cookie
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockCookie
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import java.util.concurrent.TimeUnit

/**
 * EG-521: a Google sign-in's authorization request must outlive the replica
 * that started it, and still belong to the browser that started it.
 *
 * Each repository instance stands for one replica: they share nothing but
 * Redis. A "browser" is the cookies the first leg's response set, sent back
 * on the callback; no HTTP session survives between the two legs, as none
 * does when the callback lands on the other replica or after a restart.
 */
class RedisOAuth2AuthorizationRequestRepositoryTest : RedisTest() {
    private val replicaA = RedisOAuth2AuthorizationRequestRepository(stringRedisTemplate)
    private val replicaB = RedisOAuth2AuthorizationRequestRepository(stringRedisTemplate)

    /**
     * What Spring builds for the redirect to Google, with everything the
     * callback needs back: the state, the PKCE verifier and the OIDC nonce
     * among the attributes, their public halves among the parameters.
     */
    private fun authorizationRequest(
        state: String,
        verifier: String = "verifier-1",
    ): OAuth2AuthorizationRequest =
        OAuth2AuthorizationRequest
            .authorizationCode()
            .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
            .clientId("client-id")
            .redirectUri("https://api.playchess2earn.com/login/oauth2/code/google")
            .scopes(setOf("email", "profile"))
            .state(state)
            .additionalParameters(
                mapOf(
                    "code_challenge" to "challenge-of-$verifier",
                    "code_challenge_method" to "S256",
                    "nonce" to "hashed-nonce-of-$verifier",
                ),
            ).attributes(
                mapOf(
                    "registration_id" to "google",
                    "code_verifier" to verifier,
                    "nonce" to "nonce-of-$verifier",
                ),
            ).build()

    /** The first leg: [replica] saves the request; the browser keeps what it set. */
    private fun start(
        replica: RedisOAuth2AuthorizationRequestRepository,
        authorizationRequest: OAuth2AuthorizationRequest,
    ): MockHttpServletResponse =
        MockHttpServletResponse().also {
            replica.saveAuthorizationRequest(
                authorizationRequest,
                MockHttpServletRequest("GET", "/oauth2/authorization/google"),
                it,
            )
        }

    /** Google's redirect back, carrying [cookies] as the browser sends them. */
    private fun callback(
        state: String,
        cookies: Array<Cookie>,
    ) = MockHttpServletRequest("GET", "/login/oauth2/code/google").apply {
        setParameter("state", state)
        setParameter("code", "code-from-google")
        if (cookies.isNotEmpty()) setCookies(*cookies)
    }

    private fun bindingCookie(response: MockHttpServletResponse): MockCookie {
        val cookie = response.getCookie(RedisOAuth2AuthorizationRequestRepository.BINDING_COOKIE)

        assertThat(cookie).describedAs("the binding cookie").isInstanceOf(MockCookie::class.java)

        return cookie as MockCookie
    }

    @Test
    fun `a sign-in started on one replica is found by the other`() {
        val saved = authorizationRequest("web")
        val browser = start(replicaA, saved).cookies

        val found = replicaB.removeAuthorizationRequest(callback("web", browser), MockHttpServletResponse())

        assertThat(found).isNotNull.usingRecursiveComparison().isEqualTo(saved)
    }

    @Test
    fun `loading a sign-in leaves it for the callback`() {
        val saved = authorizationRequest("web")
        val browser = start(replicaA, saved).cookies

        assertThat(replicaB.loadAuthorizationRequest(callback("web", browser)))
            .isNotNull
            .usingRecursiveComparison()
            .isEqualTo(saved)
        assertThat(replicaA.removeAuthorizationRequest(callback("web", browser), MockHttpServletResponse()))
            .isNotNull
            .usingRecursiveComparison()
            .isEqualTo(saved)
    }

    @Test
    fun `a sign-in is taken once`() {
        val browser = start(replicaA, authorizationRequest("web")).cookies

        val first = replicaB.removeAuthorizationRequest(callback("web", browser), MockHttpServletResponse())
        val second = replicaA.removeAuthorizationRequest(callback("web", browser), MockHttpServletResponse())

        assertThat(first).isNotNull
        assertThat(second).isNull()
        assertThat(replicaB.loadAuthorizationRequest(callback("web", browser))).isNull()
    }

    @Test
    fun `a started sign-in lasts ten minutes, in Redis and in the browser`() {
        val response = start(replicaA, authorizationRequest("web"))

        val keys = stringRedisTemplate.keys("*")

        assertThat(keys).hasSize(1)
        assertThat(stringRedisTemplate.getExpire(keys.single(), TimeUnit.SECONDS)).isBetween(590L, 600L)
        assertThat(bindingCookie(response).maxAge).isEqualTo(600)
    }

    @Test
    fun `the binding cookie is out of scripts' reach and goes to the callback alone`() {
        val cookie = bindingCookie(start(replicaA, authorizationRequest("web")))

        assertThat(cookie.isHttpOnly).isTrue()
        assertThat(cookie.secure).isTrue()
        // Lax, not Strict: Google's redirect back is a cross-site top-level
        // navigation, and Strict would leave the cookie behind on exactly it.
        assertThat(cookie.sameSite).isEqualTo("Lax")
        assertThat(cookie.path).isEqualTo("/login/oauth2")
    }

    @Test
    fun `a callback without the cookie finds nothing, and leaves the sign-in to the browser that started it`() {
        val saved = authorizationRequest("web")
        val browser = start(replicaA, saved).cookies

        assertThat(replicaB.loadAuthorizationRequest(callback("web", emptyArray()))).isNull()
        assertThat(replicaB.removeAuthorizationRequest(callback("web", emptyArray()), MockHttpServletResponse())).isNull()

        assertThat(replicaB.removeAuthorizationRequest(callback("web", browser), MockHttpServletResponse()))
            .isNotNull
            .usingRecursiveComparison()
            .isEqualTo(saved)
    }

    @Test
    fun `a callback with another sign-in's cookie finds nothing`() {
        val victim = start(replicaA, authorizationRequest("web")).cookies
        val stranger = start(replicaA, authorizationRequest("desktop", verifier = "verifier-2")).cookies

        assertThat(replicaB.removeAuthorizationRequest(callback("web", stranger), MockHttpServletResponse())).isNull()
        assertThat(replicaB.removeAuthorizationRequest(callback("web", victim), MockHttpServletResponse())).isNotNull
    }

    /**
     * The state is not the browser's. Before EG-521 [GoogleOAuthResolver]
     * replaced it with the device's name, so every web sign-in carried `web`.
     */
    @Test
    fun `two browsers signing in at once with the same state each get their own request`() {
        val first = authorizationRequest("web", verifier = "verifier-1")
        val second = authorizationRequest("web", verifier = "verifier-2")
        val firstBrowser = start(replicaA, first).cookies
        val secondBrowser = start(replicaB, second).cookies

        assertThat(replicaB.removeAuthorizationRequest(callback("web", firstBrowser), MockHttpServletResponse()))
            .isNotNull
            .usingRecursiveComparison()
            .isEqualTo(first)
        assertThat(replicaA.removeAuthorizationRequest(callback("web", secondBrowser), MockHttpServletResponse()))
            .isNotNull
            .usingRecursiveComparison()
            .isEqualTo(second)
    }

    @Test
    fun `a callback with the right cookie but another state finds nothing`() {
        val browser = start(replicaA, authorizationRequest("web")).cookies

        assertThat(replicaB.removeAuthorizationRequest(callback("desktop", browser), MockHttpServletResponse())).isNull()
        assertThat(replicaB.removeAuthorizationRequest(callback("web", browser), MockHttpServletResponse())).isNotNull
    }

    @Test
    fun `taking the sign-in expires the cookie`() {
        val browser = start(replicaA, authorizationRequest("web")).cookies
        val response = MockHttpServletResponse()

        replicaB.removeAuthorizationRequest(callback("web", browser), response)

        assertThat(bindingCookie(response).maxAge).isZero()
        assertThat(bindingCookie(response).path).isEqualTo("/login/oauth2")
    }

    /** A stray callback must not cut short the sign-in this browser has under way. */
    @Test
    fun `a callback that finds nothing leaves the cookie alone`() {
        val browser = start(replicaA, authorizationRequest("web")).cookies
        val response = MockHttpServletResponse()

        replicaB.removeAuthorizationRequest(callback("desktop", browser), response)

        assertThat(response.getCookie(RedisOAuth2AuthorizationRequestRepository.BINDING_COOKIE)).isNull()
    }

    @Test
    fun `saving no request takes the started one away`() {
        val browser = start(replicaA, authorizationRequest("web")).cookies

        replicaB.saveAuthorizationRequest(null, callback("web", browser), MockHttpServletResponse())

        assertThat(replicaA.removeAuthorizationRequest(callback("web", browser), MockHttpServletResponse())).isNull()
    }
}
