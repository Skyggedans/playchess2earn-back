package com.playchess2earn.chess.security.oauth2

import com.playchess2earn.chess.configuration.JwtProps
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.security.jwt.JwtProvider
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler
import org.springframework.stereotype.Component
import org.springframework.web.util.UriComponentsBuilder
import java.io.IOException

@Component
class OAuth2AuthenticationSuccessHandler(
    private val jwtProps: JwtProps,
    private val jwtProvider: JwtProvider,
) : SimpleUrlAuthenticationSuccessHandler() {
    @Throws(IOException::class)
    override fun onAuthenticationSuccess(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
    ) {
        val targetUrl = determineTargetUrl(request, response, authentication)

        if (response.isCommitted) {
            // log.debug("Response has already been committed")
            return
        }

        clearAuthenticationAttributes(request, response)
        redirectStrategy.sendRedirect(request, response, targetUrl)
    }

    override fun determineTargetUrl(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
    ): String {
        val accessToken = jwtProvider.createAccessToken(authentication)
        val refreshToken = jwtProvider.createRefreshToken()
        val state = jwtProps.getRedirectUri(request.getParameter("state")) ?: throw ApiException(
            HttpStatus.NOT_FOUND.value(),
            "Device not found"
        )

        return UriComponentsBuilder.fromUriString(state.endpoint!!)
            .host(state.host)
            .queryParam("accessToken", accessToken)
            .queryParam("refreshToken", refreshToken)
            .build()
            .toUriString()
    }

    protected fun clearAuthenticationAttributes(request: HttpServletRequest, response: HttpServletResponse) {
        super.clearAuthenticationAttributes(request)
    }
}