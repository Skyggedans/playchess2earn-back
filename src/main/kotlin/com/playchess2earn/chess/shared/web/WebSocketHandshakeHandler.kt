package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import org.springframework.http.server.ServerHttpRequest
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.server.support.DefaultHandshakeHandler
import java.security.Principal


@Component
class WebSocketHandshakeHandler(
    private val jwtProvider: JwtProvider,
    private val tokenDenylistService: TokenDenylistService,
) : DefaultHandshakeHandler() {
    override fun determineUser(
        request: ServerHttpRequest, wsHandler: WebSocketHandler, attributes: MutableMap<String, Any>
    ): Principal? {
        val query = request.uri.query ?: ""

        if (!query.startsWith(TOKEN_QUERY)) {
            return SecurityContextHolder.getContext().authentication
        }

        val token = query.substring(TOKEN_QUERY.length)

        if (token.isEmpty()) {
            return SecurityContextHolder.getContext().authentication
        }

        // A revoked session's token leaves the socket a guest, as the HTTP filter
        // leaves its request anonymous (EG-535). A socket opened before the
        // revoke keeps its user until it closes (EG-537).
        if (jwtProvider.validateToken(token) && !tokenDenylistService.isRevoked(jwtProvider.sessionIdOf(token))) {
            val authentication = jwtProvider.getAuthentication(token)

            SecurityContextHolder.getContext().authentication = authentication
        }

        return SecurityContextHolder.getContext().authentication
    }

    companion object {
        private const val TOKEN_QUERY = "token="

        /** The session attribute naming the auth session the socket's token belongs to (EG-537). */
        const val AUTH_SESSION_ATTRIBUTE = "authSessionId"

        /** The session attribute set when that auth session was already revoked at the handshake. */
        const val AUTH_SESSION_REVOKED_ATTRIBUTE = "authSessionRevoked"
    }
}