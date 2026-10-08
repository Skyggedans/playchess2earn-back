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

        if (!jwtProvider.validateToken(token)) {
            return SecurityContextHolder.getContext().authentication
        }

        val sessionId = jwtProvider.sessionIdOf(token)
        val revoked = tokenDenylistService.isRevoked(sessionId)

        // Kept with the socket, so that a revoke can find it later; marked
        // when the session is revoked already, so that its CONNECTED closes
        // it at once (EG-537). A token from before sessions names none.
        if (sessionId != null) {
            attributes[AUTH_SESSION_ATTRIBUTE] = sessionId

            if (revoked) attributes[AUTH_SESSION_REVOKED_ATTRIBUTE] = true
        }

        // A revoked session's token leaves the socket a guest, as the HTTP filter
        // leaves its request anonymous (EG-535); so does a closed account's (EG-540).
        if (!revoked) {
            val authentication = jwtProvider.getAuthentication(token)

            if (authentication != null) SecurityContextHolder.getContext().authentication = authentication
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