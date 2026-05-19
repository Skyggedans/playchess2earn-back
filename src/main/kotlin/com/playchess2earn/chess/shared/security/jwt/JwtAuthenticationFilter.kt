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
    private val jwtProvider: JwtProvider
) : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest, response: HttpServletResponse, filterChain: FilterChain,
    ) {
        jwtProvider
            .resolveToken(request)
            ?.let {
                if (StringUtils.hasText(it) && jwtProvider.validateToken(it)) {
                    val authentication = jwtProvider.getAuthentication(it)

                    SecurityContextHolder.getContext().authentication = authentication
                }
            }

        filterChain.doFilter(request, response)
    }
}