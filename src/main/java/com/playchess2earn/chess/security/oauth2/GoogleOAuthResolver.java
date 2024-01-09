package com.playchess2earn.chess.security.oauth2;

import com.playchess2earn.chess.configuration.JwtProps;
import com.playchess2earn.chess.exception.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.stereotype.Component;

@Component
public class GoogleOAuthResolver implements OAuth2AuthorizationRequestResolver {

    @Autowired
    private JwtProps jwtProps;

    @Autowired
    private ClientRegistrationRepository clientRegistrationRepository;

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
        OAuth2AuthorizationRequest authorizationRequest = new DefaultOAuth2AuthorizationRequestResolver(
                clientRegistrationRepository, OAuth2AuthorizationRequestRedirectFilter.DEFAULT_AUTHORIZATION_REQUEST_BASE_URI)
                .resolve(request);
        if (authorizationRequest == null) {
            return null;
        }
        OAuth2AuthorizationRequest.Builder authRequest = OAuth2AuthorizationRequest
                .from(authorizationRequest);

        String device = request.getParameter("device");
        if (device != null) {
            if (!jwtProps.getRedirectsUri().containsKey(device)) {
                throw new ApiException(400, "Device not found");
            }
            authRequest.state(device);
        }

        return authRequest.build();
    }

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
        return null;
    }

}
