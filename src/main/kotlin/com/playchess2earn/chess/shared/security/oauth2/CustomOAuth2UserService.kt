package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.AuthProvider
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.stereotype.Service


@Service
class CustomOAuth2UserService(
    private val userService: UserService,
    private val userRepository: UserRepository
) : DefaultOAuth2UserService() {
    override fun loadUser(userRequest: OAuth2UserRequest): OAuth2User {
        val provider = userRequest.clientRegistration.registrationId
        val oAuth2User = super.loadUser(userRequest)
        val oAuth2UserInfo = OAuth2UserFactory.getOAuth2UserInfo(provider, oAuth2User.attributes)

        return when (val user = userRepository.findByEmail(oAuth2UserInfo.email)) {
            null -> userService.createOauth2User(oAuth2UserInfo)
            else -> {
                if (user.provider == AuthProvider.LOCAL) {
                    throw ApiException(
                        HttpStatus.CONFLICT,
                        "User already registered with local provider"
                    )
                }

                userService.updateOauth2User(user, oAuth2UserInfo)
            }
        }.let {
            UserPrincipal(it, oAuth2User.attributes)
        }
    }
}