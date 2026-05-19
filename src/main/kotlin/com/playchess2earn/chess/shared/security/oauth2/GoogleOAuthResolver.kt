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


@Component
class GoogleOAuthResolver(
    private val deviceAuthProps: DeviceAuthProperties,
    private val clientRegistrationRepository: ClientRegistrationRepository
) : OAuth2AuthorizationRequestResolver {
    override fun resolve(request: HttpServletRequest): OAuth2AuthorizationRequest? {
        return DefaultOAuth2AuthorizationRequestResolver(
            clientRegistrationRepository,
            OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI
        )
            .resolve(request)
            ?.let {
                val authRequest = OAuth2AuthorizationRequest.from(it)

                request
                    .getParameter("device")
                    ?.let { device ->
                        deviceAuthProps
                            .getRedirectUri(device)
                            ?: throw ApiException(HttpStatus.NOT_FOUND, "Device not found")

                        authRequest.state(device)
                    }

                authRequest.build()
            }
    }

    override fun resolve(
        request: HttpServletRequest,
        clientRegistrationId: String,
    ): OAuth2AuthorizationRequest? {
        return DefaultOAuth2AuthorizationRequestResolver(
            clientRegistrationRepository,
            OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI
        )
            .resolve(request, clientRegistrationId)
            ?.let {
                val authRequest = OAuth2AuthorizationRequest.from(it)

                request
                    .getParameter("device")
                    ?.let { device ->
                        deviceAuthProps
                            .getRedirectUri(device)
                            ?: throw ApiException(HttpStatus.NOT_FOUND, "Device not found")

                        authRequest.state(device)
                    }

                authRequest.build()
            }
    }
}