package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.shared.security.DeviceAuthProperties
import com.playchess2earn.chess.shared.exception.ApiException
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.stereotype.Component
import java.util.Base64


/**
 * Spring's authorization request for Google, with the place the sign-in must
 * return to written into its `state`: the device's name, or the app's own
 * redirect_uri behind [DYNAMIC_PREFIX]. The success and failure handlers read
 * it back from the callback through [OAuth2RedirectTargetResolver], so even a
 * callback whose request is gone is sent home with its error.
 *
 * The target rides behind Spring's random state, after [TARGET_SEPARATOR],
 * never instead of it (EG-521). A state that is only `web` is the same for
 * every web sign-in, so an attacker's callback would match the request of a
 * victim whose own sign-in is under way, and sign the victim in as the
 * attacker.
 */
@Component
class GoogleOAuthResolver(
    private val deviceAuthProps: DeviceAuthProperties,
    private val clientRegistrationRepository: ClientRegistrationRepository
) : OAuth2AuthorizationRequestResolver {
    override fun resolve(request: HttpServletRequest): OAuth2AuthorizationRequest? =
        resolveWithCustomState(
            DefaultOAuth2AuthorizationRequestResolver(
                clientRegistrationRepository,
                OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI
            ).resolve(request),
            request
        )

    override fun resolve(
        request: HttpServletRequest,
        clientRegistrationId: String,
    ): OAuth2AuthorizationRequest? =
        resolveWithCustomState(
            DefaultOAuth2AuthorizationRequestResolver(
                clientRegistrationRepository,
                OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI
            ).resolve(request, clientRegistrationId),
            request
        )

    private fun resolveWithCustomState(
        base: OAuth2AuthorizationRequest?,
        request: HttpServletRequest,
    ): OAuth2AuthorizationRequest? {
        base ?: return null

        val authRequest = OAuth2AuthorizationRequest.from(base)
        val redirectUri = request.getParameter("redirect_uri")
        val device = request.getParameter("device")

        when {
            redirectUri != null -> {
                if (!deviceAuthProps.isAllowedRedirectUri(redirectUri))
                    throw ApiException(HttpStatus.BAD_REQUEST, "redirect_uri not allowed")
                authRequest.state(withTarget(base, DYNAMIC_PREFIX + Base64.getUrlEncoder().encodeToString(redirectUri.toByteArray())))
            }
            device != null -> {
                if (deviceAuthProps.getRedirectUri(device) == null)
                    throw ApiException(HttpStatus.NOT_FOUND, "Device not found")
                authRequest.state(withTarget(base, device))
            }
        }

        return authRequest.build()
    }

    private fun withTarget(
        base: OAuth2AuthorizationRequest,
        target: String,
    ): String = base.state + TARGET_SEPARATOR + target

    companion object {
        const val DYNAMIC_PREFIX = "dynamic:"

        /**
         * Between the random part of the state and the target. Spring's state
         * is URL-safe Base64, which has no dot.
         */
        const val TARGET_SEPARATOR = "."
    }
}