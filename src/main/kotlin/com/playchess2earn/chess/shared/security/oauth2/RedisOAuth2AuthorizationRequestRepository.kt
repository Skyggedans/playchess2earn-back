package com.playchess2earn.chess.shared.security.oauth2

import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseCookie
import org.springframework.security.jackson2.SecurityJackson2Modules
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.HexFormat

/**
 * Where a Google sign-in's authorization request waits between the redirect
 * to Google and the callback: Redis, so the callback finds it on any replica
 * and after a restart (EG-521).
 *
 * Spring's default kept it in the HTTP session of the replica that answered
 * the redirect, and that session was also what bound the callback to the
 * browser that started the sign-in. The binding is kept by a cookie instead:
 * the first leg sets a random flow id in [BINDING_COOKIE], and the request is
 * stored under a hash of that id and the state. A callback without the
 * cookie, or with another browser's, names a key that holds nothing, so it can
 * neither finish a sign-in nor spend somebody else's. The state, random again
 * (see [GoogleOAuthResolver]), names the one sign-in, so a callback carrying
 * another sign-in's state finds nothing even in a browser with a sign-in of
 * its own under way: login CSRF stays closed. The key takes both, and never
 * the state alone, which before EG-521 was `web` for every web sign-in.
 *
 * SameSite=Lax, not Strict: Google's redirect back is a top-level navigation
 * from another site, in a popup too, and Lax cookies travel on it. The path
 * keeps the cookie off every other request. Redis holds a hash of the flow id,
 * never the id itself.
 *
 * Stored as JSON through Spring Security's own Jackson modules, on a mapper
 * of its own. They know the request's shape and admit only the types it is
 * made of, where JDK deserialisation would trust whatever class a Redis value
 * names. The request holds strings only: no `java.time` type, and the app's
 * mapper is untouched.
 */
@Component
class RedisOAuth2AuthorizationRequestRepository(
    private val redis: StringRedisTemplate,
) : AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
    private val mapper = ObjectMapper().registerModules(SecurityJackson2Modules.getModules(javaClass.classLoader))
    private val random = SecureRandom()

    override fun loadAuthorizationRequest(request: HttpServletRequest): OAuth2AuthorizationRequest? {
        val key = keyOf(request) ?: return null

        return redis.opsForValue().get(key)?.let(::read)
    }

    override fun saveAuthorizationRequest(
        authorizationRequest: OAuth2AuthorizationRequest?,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        if (authorizationRequest == null) {
            val _ = removeAuthorizationRequest(request, response)

            return
        }

        val flowId = ByteArray(FLOW_ID_BYTES).also(random::nextBytes).let(Base64.getUrlEncoder().withoutPadding()::encodeToString)

        redis.opsForValue().set(key(flowId, authorizationRequest.state), mapper.writeValueAsString(authorizationRequest), TTL)
        response.addHeader(HttpHeaders.SET_COOKIE, bindingCookie(flowId, TTL).toString())
    }

    /**
     * Takes the request, atomically: of two callbacks with the same code
     * exactly one gets it. The cookie is spent with it. A callback that finds
     * nothing leaves the cookie alone, so a stray one cannot cut short the
     * sign-in this browser has under way.
     */
    override fun removeAuthorizationRequest(
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): OAuth2AuthorizationRequest? {
        val key = keyOf(request) ?: return null
        val taken = redis.opsForValue().getAndDelete(key) ?: return null

        response.addHeader(HttpHeaders.SET_COOKIE, bindingCookie("", Duration.ZERO).toString())

        return read(taken)
    }

    private fun keyOf(request: HttpServletRequest): String? {
        val flowId = request.cookies?.firstOrNull { it.name == BINDING_COOKIE }?.value
        val state = request.getParameter(OAuth2ParameterNames.STATE)

        if (flowId.isNullOrEmpty() || state == null) return null

        return key(flowId, state)
    }

    /** The flow id is URL-safe Base64, so the colon cannot be part of it. */
    private fun key(
        flowId: String,
        state: String,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$flowId:$state".toByteArray())

        return KEY_PREFIX + HexFormat.of().formatHex(digest)
    }

    private fun read(json: String): OAuth2AuthorizationRequest = mapper.readValue(json, OAuth2AuthorizationRequest::class.java)

    private fun bindingCookie(
        value: String,
        maxAge: Duration,
    ): ResponseCookie =
        ResponseCookie
            .from(BINDING_COOKIE, value)
            .httpOnly(true)
            .secure(true)
            .sameSite("Lax")
            .path(CALLBACK_PATH)
            .maxAge(maxAge)
            .build()

    companion object {
        /** The cookie that binds a sign-in to the browser that started it. */
        const val BINDING_COOKIE = "pc2e_oauth2_flow"

        /** How long a started sign-in may take at Google. */
        val TTL: Duration = Duration.ofMinutes(10)

        private const val KEY_PREFIX = "oauth2:authorization-request:"

        /** Where Google sends the browser back: `/login/oauth2/code/{registrationId}`. */
        private const val CALLBACK_PATH = "/login/oauth2"

        private const val FLOW_ID_BYTES = 32
    }
}
