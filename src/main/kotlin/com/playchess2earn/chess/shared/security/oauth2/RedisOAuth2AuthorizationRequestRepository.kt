package com.playchess2earn.chess.shared.security.oauth2

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import java.time.Duration

/**
 * Where a Google sign-in's authorization request waits between the redirect
 * to Google and the callback.
 *
 * Still the HTTP session, as Spring's default keeps it: a scaffold for
 * EG-521's tests, which take [redis] already.
 */
class RedisOAuth2AuthorizationRequestRepository(
    @Suppress("unused") private val redis: StringRedisTemplate,
) : AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    private val sessions = HttpSessionOAuth2AuthorizationRequestRepository()

    override fun loadAuthorizationRequest(request: HttpServletRequest): OAuth2AuthorizationRequest? =
        sessions.loadAuthorizationRequest(request)

    override fun saveAuthorizationRequest(
        authorizationRequest: OAuth2AuthorizationRequest?,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) = sessions.saveAuthorizationRequest(authorizationRequest, request, response)

    override fun removeAuthorizationRequest(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): OAuth2AuthorizationRequest? = sessions.removeAuthorizationRequest(request, response)

    companion object {
        /** The cookie that binds a sign-in to the browser that started it. */
        const val BINDING_COOKIE = "pc2e_oauth2_flow"

        /** How long a started sign-in may take at Google. */
        val TTL: Duration = Duration.ofMinutes(10)
    }
}
