package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.DeviceAuthProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler
import org.springframework.stereotype.Component
import org.springframework.web.util.UriComponentsBuilder
import java.util.Base64


@Component
class OAuth2AuthenticationSuccessHandler(
    private val deviceAuthProps: DeviceAuthProperties,
    private val jwtProvider: JwtProvider,
    private val sessionService: SessionService,
) : SimpleUrlAuthenticationSuccessHandler() {
    override fun onAuthenticationSuccess(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
    ) {
        val targetUrl = determineTargetUrl(request, response, authentication)

        if (response.isCommitted) {
            return
        }

        clearAuthenticationAttributes(request)
        redirectStrategy.sendRedirect(request, response, targetUrl)
    }

    override fun determineTargetUrl(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication
    ): String {
        // Browser redirect — no X-Device-Name header; the session's device label
        // is derived client-side from the stored User-Agent instead.
        val userId = (authentication.principal as UserPrincipal).id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
        val sessionId = sessionService.create(userId, request)
        val accessToken = jwtProvider.createAccessToken(authentication, sessionId)
        val refreshToken = jwtProvider.createRefreshToken(sessionId)
        val state = request.getParameter("state") ?: ""

        val endpoint = if (state.startsWith(GoogleOAuthResolver.DYNAMIC_PREFIX)) {
            val decoded = String(Base64.getUrlDecoder().decode(state.removePrefix(GoogleOAuthResolver.DYNAMIC_PREFIX)))

            if (!deviceAuthProps.isAllowedRedirectUri(decoded))
                throw ApiException(HttpStatus.BAD_REQUEST, "redirect_uri not allowed")

            decoded
        } else {
            deviceAuthProps.getRedirectUri(state)?.endpoint
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Device not found")
        }

        return UriComponentsBuilder.fromUriString(endpoint)
            .queryParam("accessToken", accessToken)
            .queryParam("refreshToken", refreshToken)
            .build()
            .toUriString()
    }
}