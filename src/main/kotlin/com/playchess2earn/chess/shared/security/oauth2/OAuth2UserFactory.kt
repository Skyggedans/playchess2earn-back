package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.user.AuthProvider
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error

object OAuth2UserFactory {
    /**
     * Reads a provider's userinfo. A registration this build has no reader for
     * is refused as OAUTH_FAILED: it runs inside the security filter chain,
     * where only an [OAuth2AuthenticationException] carries a code back to the
     * app. The `javax.naming.AuthenticationException` this used to throw -- a
     * checked JNDI exception smuggled out with `@SneakyThrows` -- would have been
     * a 500 the day a second provider was registered (EG-428).
     */
    fun getOAuth2UserInfo(
        registrationId: String,
        attributes: Map<String, Any>,
    ): OAuth2UserInfo {
        if (!registrationId.equals(AuthProvider.GOOGLE.toString(), ignoreCase = true)) {
            throw OAuth2AuthenticationException(
                OAuth2Error(OAuth2RefusalCodes.OAUTH_FAILED, "Unsupported sign-in provider: $registrationId", null),
            )
        }

        return GoogleOAuth2UserInfo(attributes)
    }
}
