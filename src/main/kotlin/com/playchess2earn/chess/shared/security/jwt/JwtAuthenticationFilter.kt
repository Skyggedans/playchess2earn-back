package com.playchess2earn.chess.shared.security.jwt

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.util.StringUtils
import org.springframework.web.filter.OncePerRequestFilter


@Component
class JwtAuthenticationFilter(
    private val jwtProvider: JwtProvider,
    private val tokenDenylistService: TokenDenylistService,
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest, response: HttpServletResponse, filterChain: FilterChain,
    ) {
        jwtProvider
            .resolveToken(request)
            ?.let {
                if (StringUtils.hasText(it) && jwtProvider.validateToken(it)) {
                    val sessionId = jwtProvider.sessionIdOf(it)

                    // Revoked session → leave the request anonymous; protected routes then 401.
                    // A null sessionId is a pre-sessions token: authenticate it as before (it
                    // expires naturally) — never let a missing claim skip a real denylist entry.
                    if (sessionId != null && tokenDenylistService.isRevoked(sessionId)) {
                        filterChain.doFilter(request, response)

                        return
                    }

                    val authentication = jwtProvider.getAuthentication(it)

                    SecurityContextHolder.getContext().authentication = authentication
                    request.setAttribute(CURRENT_SESSION_ID_ATTRIBUTE, sessionId)
                }
            }

        filterChain.doFilter(request, response)
    }

    companion object {
        /** Request attribute holding the caller's auth-session id, read by the session controller. */
        const val CURRENT_SESSION_ID_ATTRIBUTE = "authSessionId"
    }
}