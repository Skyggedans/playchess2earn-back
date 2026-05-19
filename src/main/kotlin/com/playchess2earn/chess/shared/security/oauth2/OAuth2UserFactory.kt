package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.user.AuthProvider
import lombok.SneakyThrows
import javax.naming.AuthenticationException


object OAuth2UserFactory {
    @SneakyThrows
    fun getOAuth2UserInfo(registrationId: String, attributes: Map<String, Any>): OAuth2UserInfo {
        if (registrationId.equals(AuthProvider.GOOGLE.toString(), ignoreCase = true)) {
            return GoogleOAuth2UserInfo(attributes)
        } else {
            throw AuthenticationException()
        }
    }
}