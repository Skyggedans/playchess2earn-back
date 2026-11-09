package com.playchess2earn.chess.user

import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.session.AccountStatusProvider
import com.playchess2earn.chess.session.AuthSession
import com.playchess2earn.chess.session.AuthSessionRepository
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationFilter
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.shared.web.RevokedSockets
import com.playchess2earn.chess.shared.web.WebSocketHandshakeHandler
import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyIterable
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.server.ServletServerHttpRequest
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder
import org.springframework.web.socket.handler.TextWebSocketHandler
import java.security.Principal
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * What a sign-out leaves of a session's tokens, through the real pieces: the
 * HTTP filter, the WebSocket handshake and the refresh, on a live Redis with
 * the keys a sign-out really writes (EG-538).
 *
 * Before EG-538 nothing: the client forgot its tokens and the server never
 * heard of it, so a copied access token kept authenticating HTTP and the
 * handshake for up to 24 h, and a copied refresh token kept minting new ones
 * for as long as it lasted.
 */
class LogoutRedisTest : RedisTest() {
    private val props = JwtProperties(secretKey = "k".repeat(64), accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168)

    private val user = User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = true)

    private val userRepository = mock(UserRepository::class.java)

    private val jwtProvider = JwtProvider(props, userRepository)

    private val roundTrips = AtomicInteger()

    private val denylist = TokenDenylistService(countingTemplate(roundTrips), props)

    /** The `auth_sessions` table, as far as the session service asks it. */
    private val rows = mutableMapOf<UUID, AuthSession>()

    private val authSessionRepository = mock(AuthSessionRepository::class.java)

    private val sessionService =
        SessionService(authSessionRepository, denylist, mock(RevokedSockets::class.java), AccountStatusProvider { true })

    private val filter = JwtAuthenticationFilter(jwtProvider, denylist)

    private val mvc: MockMvc =
        MockMvcBuilders
            .standaloneSetup(
                AuthController(mock(AuthenticationManager::class.java), mock(UserService::class.java), jwtProvider, sessionService, mock(AuthRateLimiter::class.java)),
            ).addFilters<StandaloneMockMvcBuilder>(filter)
            .build()

    private val handshake = Handshake(jwtProvider, denylist)

    private lateinit var accessToken: String

    private lateinit var refreshToken: String

    @BeforeEach
    fun signIn() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user)

        given(authSessionRepository.findAllById(nn(anyIterable<UUID>()))).willAnswer { call ->
            @Suppress("UNCHECKED_CAST")
            (call.arguments[0] as Iterable<UUID>).mapNotNull(rows::get)
        }
        given(authSessionRepository.findByIdAndUserId(nn(any(UUID::class.java)), anyLong())).willAnswer { call ->
            rows[call.arguments[0] as UUID]?.takeIf { it.userId == call.arguments[1] as Long }
        }
        given(authSessionRepository.findByUserIdAndRevokedFalseOrderByLastActiveAtDesc(anyLong())).willAnswer { call ->
            rows.values.filter { it.userId == call.arguments[0] as Long && !it.revoked }
        }
        given(authSessionRepository.save(nn(any(AuthSession::class.java)))).willAnswer { call ->
            (call.arguments[0] as AuthSession).also { rows[it.id] = it }
        }

        rows[SESSION] = AuthSession(id = SESSION, userId = 7L)

        val principal = UserPrincipal(user)

        accessToken =
            jwtProvider.createAccessToken(
                UsernamePasswordAuthenticationToken(principal, "", principal.authorities),
                SESSION.toString(),
            )
        refreshToken = jwtProvider.createRefreshToken(SESSION.toString())
    }

    @AfterEach
    fun clearContext() = SecurityContextHolder.clearContext()

    @Test
    fun `before the sign-out, the session's tokens work everywhere`() {
        // Without this, the checks below could pass on tokens that never worked.
        assertThat(userOnHttp(accessToken)).isEqualTo(7L)
        assertThat(userOnSocket(accessToken)).isEqualTo(7L)
        assertThat(sessionService.rotate(7L, SESSION.toString(), 0, MockHttpServletRequest()).id).isEqualTo(SESSION.toString())
    }

    @Test
    fun `after the sign-out, its access token is anonymous on HTTP`() {
        signOut(bearer = accessToken, body = """{"refreshToken":"$refreshToken"}""")

        assertThat(userOnHttp(accessToken)).isNull()
    }

    @Test
    fun `after the sign-out, its access token opens no authenticated socket`() {
        signOut(bearer = accessToken, body = """{"refreshToken":"$refreshToken"}""")

        val attributes = mutableMapOf<String, Any>()

        assertThat(userOnSocket(accessToken, attributes)).isNull()
        assertThat(attributes).containsEntry(WebSocketHandshakeHandler.AUTH_SESSION_REVOKED_ATTRIBUTE, true)
    }

    @Test
    fun `after the sign-out, its refresh token is refused`() {
        signOut(bearer = accessToken, body = """{"refreshToken":"$refreshToken"}""")

        val refused =
            assertThrows(ApiException::class.java) {
                sessionService.rotate(7L, jwtProvider.sessionIdOf(refreshToken), 0, MockHttpServletRequest())
            }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `the refresh token alone signs the session out, its access token expired or lost`() {
        // Back after a day: the access token is long dead, the refresh token not.
        signOut(body = """{"refreshToken":"$refreshToken"}""")

        assertThat(userOnHttp(accessToken)).isNull()
        assertThrows(ApiException::class.java) {
            sessionService.rotate(7L, SESSION.toString(), 0, MockHttpServletRequest())
        }
    }

    @Test
    fun `a second sign-out is a 204 too, and writes nothing`() {
        signOut(bearer = accessToken, body = """{"refreshToken":"$refreshToken"}""")

        val saves = savesSoFar()

        roundTrips.set(0)

        signOut(body = """{"accessToken":"$accessToken","refreshToken":"$refreshToken"}""")

        assertThat(savesSoFar()).isEqualTo(saves)
        assertThat(roundTrips.get()).isZero()
    }

    /** `POST /auth/logout` through the real filter, which answers 204 whatever it is sent. */
    private fun signOut(
        bearer: String? = null,
        body: String? = null,
    ) {
        val request =
            post("/auth/logout").apply {
                bearer?.let { header("Authorization", "Bearer $it") }
                body?.let { contentType(MediaType.APPLICATION_JSON).content(it) }
            }

        mvc.perform(request).andExpect(status().isNoContent)

        SecurityContextHolder.clearContext()
    }

    /** The user an authenticated HTTP request with [token] runs as, or null for anonymous. */
    private fun userOnHttp(token: String): Long? {
        var seen: Authentication? = null

        val request =
            MockHttpServletRequest("GET", "/user/@me/sessions").apply { addHeader("Authorization", "Bearer $token") }

        filter.doFilter(
            request,
            MockHttpServletResponse(),
            FilterChain { _, _ -> seen = SecurityContextHolder.getContext().authentication },
        )

        SecurityContextHolder.clearContext()

        return (seen?.principal as? UserPrincipal)?.id
    }

    /** The user a socket opened with [token] speaks for, or null for a guest. */
    private fun userOnSocket(
        token: String,
        attributes: MutableMap<String, Any> = mutableMapOf(),
    ): Long? {
        val principal = handshake.userFor(token, attributes)

        SecurityContextHolder.clearContext()

        return ((principal as? UsernamePasswordAuthenticationToken)?.principal as? UserPrincipal)?.id
    }

    // Launders a Mockito matcher (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun savesSoFar(): Int = mockingDetails(authSessionRepository).invocations.count { it.method.name == "save" }

    /** The handshake as Spring calls it, for a SockJS WebSocket request carrying a token. */
    private class Handshake(
        jwtProvider: JwtProvider,
        tokenDenylistService: TokenDenylistService,
    ) : WebSocketHandshakeHandler(jwtProvider, tokenDenylistService) {
        fun userFor(
            token: String,
            attributes: MutableMap<String, Any>,
        ): Principal? {
            val request =
                MockHttpServletRequest("GET", "/ws/123/abcdefgh/websocket").apply { queryString = "token=$token" }

            return determineUser(ServletServerHttpRequest(request), TextWebSocketHandler(), attributes)
        }
    }

    private companion object {
        val SESSION: UUID = UUID.fromString("5b0c6a8e-1f7e-4b8e-9d55-1d2f3c4b5a69")
    }
}
