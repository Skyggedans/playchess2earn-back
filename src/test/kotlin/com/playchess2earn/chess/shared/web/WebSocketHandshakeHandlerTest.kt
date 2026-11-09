package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.copy
import io.jsonwebtoken.Jwts
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.http.server.ServletServerHttpRequest
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.AuthorityUtils
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.handler.TextWebSocketHandler
import java.security.Principal
import java.util.Date

/**
 * Who a STOMP socket speaks for is decided once, at the handshake, from the
 * `?token=` access token (EG-535). A token whose session was revoked must not
 * open an authenticated socket: the HTTP filter leaves such a request
 * anonymous, and the socket is left a guest the same way.
 *
 * The token's auth session is kept with the socket, in its session
 * attributes, so that a later revoke can find the socket and close it, and a
 * session already revoked at the handshake is marked so (EG-537).
 */
class WebSocketHandshakeHandlerTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER), enabled = true)

    private val userRepository = mock(UserRepository::class.java)

    private val jwtProvider =
        JwtProvider(
            JwtProperties(secretKey = "k".repeat(64), accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
            userRepository,
        )

    private val tokenDenylistService = mock(TokenDenylistService::class.java)

    private val handler = Exposed(jwtProvider, tokenDenylistService)

    private val guest =
        AnonymousAuthenticationToken("key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"))

    @BeforeEach
    fun signedOutRequest() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user)

        // What the anonymous filter leaves on a request with no Authorization header.
        SecurityContextHolder.getContext().authentication = guest
    }

    @AfterEach
    fun clearContext() = SecurityContextHolder.clearContext()

    @Test
    fun `a live session's token opens a socket as its user`() {
        given(tokenDenylistService.isRevoked(SESSION)).willReturn(false)

        assertThat(userIdOf(handler.userFor(accessToken(SESSION)))).isEqualTo(7L)
    }

    @Test
    fun `a revoked session's token opens a guest socket`() {
        given(tokenDenylistService.isRevoked(SESSION)).willReturn(true)

        val principal = handler.userFor(accessToken(SESSION))

        assertThat(userIdOf(principal)).isNull()
        assertThat(principal).isSameAs(guest)
        assertThat(userIdOf(SecurityContextHolder.getContext().authentication)).isNull()
    }

    /**
     * A closed account's token is no better than a revoked one (EG-540). Its
     * sessions are revoked when it closes (EG-538); this covers a token that
     * names no session, and any session minted after the closure.
     */
    @Test
    fun `a closed account's token opens a guest socket`() {
        given(userRepository.findByEmailIgnoringCase(user.email)).willReturn(user.copy(enabled = false))
        given(tokenDenylistService.isRevoked(SESSION)).willReturn(false)

        val principal = handler.userFor(accessToken(SESSION))

        assertThat(principal).isSameAs(guest)
        assertThat(userIdOf(SecurityContextHolder.getContext().authentication)).isNull()
    }

    /** As on HTTP: a refresh token is for `/auth/token` alone (EG-693). */
    @Test
    fun `a refresh token opens a guest socket`() {
        given(tokenDenylistService.isRevoked(SESSION)).willReturn(false)

        assertThat(handler.userFor(jwtProvider.createRefreshToken(SESSION))).isSameAs(guest)
    }

    @Test
    fun `a token from before sessions still opens a socket as its user, as on HTTP`() {
        assertThat(userIdOf(handler.userFor(sessionlessToken()))).isEqualTo(7L)
    }

    @Test
    fun `a live session's token leaves its session id with the socket`() {
        given(tokenDenylistService.isRevoked(SESSION)).willReturn(false)

        assertThat(handler.attributesFor(accessToken(SESSION)))
            .containsExactlyInAnyOrderEntriesOf(mapOf(WebSocketHandshakeHandler.AUTH_SESSION_ATTRIBUTE to SESSION))
    }

    @Test
    fun `a revoked session's token leaves its session id with the socket, marked revoked`() {
        given(tokenDenylistService.isRevoked(SESSION)).willReturn(true)

        assertThat(handler.attributesFor(accessToken(SESSION)))
            .containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    WebSocketHandshakeHandler.AUTH_SESSION_ATTRIBUTE to SESSION,
                    WebSocketHandshakeHandler.AUTH_SESSION_REVOKED_ATTRIBUTE to true,
                ),
            )
    }

    @Test
    fun `a token from before sessions leaves no session id, as there is nothing to revoke`() {
        assertThat(handler.attributesFor(sessionlessToken())).isEmpty()
    }

    private fun sessionlessToken(): String =
        Jwts
            .builder()
            .signWith(jwtProvider.key, Jwts.SIG.HS512)
            .subject(user.email)
            .claim(JwtProvider.TOKEN_TYPE_CLAIM, JwtProvider.ACCESS_TOKEN)
            .expiration(Date(System.currentTimeMillis() + 60_000))
            .compact()

    private fun accessToken(sessionId: String): String {
        val principal = UserPrincipal(user)

        return jwtProvider.createAccessToken(
            UsernamePasswordAuthenticationToken(principal, "", principal.authorities),
            sessionId,
        )
    }

    private fun userIdOf(principal: Principal?): Long? =
        ((principal as? UsernamePasswordAuthenticationToken)?.principal as? UserPrincipal)?.id

    /** The handshake as Spring calls it, for a SockJS WebSocket request carrying [token]. */
    private class Exposed(
        jwtProvider: JwtProvider,
        tokenDenylistService: TokenDenylistService,
    ) : WebSocketHandshakeHandler(jwtProvider, tokenDenylistService) {
        private val wsHandler: WebSocketHandler = TextWebSocketHandler()

        fun userFor(
            token: String,
            attributes: MutableMap<String, Any> = mutableMapOf(),
        ): Principal? {
            val request =
                MockHttpServletRequest("GET", "/ws/123/abcdefgh/websocket").apply { queryString = "token=$token" }

            return determineUser(ServletServerHttpRequest(request), wsHandler, attributes)
        }

        /** The session attributes the handshake leaves for a socket opened with [token]. */
        fun attributesFor(token: String): Map<String, Any> = mutableMapOf<String, Any>().also { userFor(token, it) }
    }

    private companion object {
        const val SESSION = "5b0c6a8e-1f7e-4b8e-9d55-1d2f3c4b5a69"
    }
}
