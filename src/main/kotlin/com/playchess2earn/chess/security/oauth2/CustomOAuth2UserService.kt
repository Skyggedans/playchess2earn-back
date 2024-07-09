package com.playchess2earn.chess.security.oauth2

import com.playchess2earn.chess.enums.AuthProvider
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.repository.UserRepository
import com.playchess2earn.chess.security.UserPrincipal
import com.playchess2earn.chess.service.UserService
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.stereotype.Service
import java.util.*

@Service
class CustomOAuth2UserService(
    private val userService: UserService,
    private val userRepository: UserRepository,
) : DefaultOAuth2UserService() {
    @Throws(OAuth2AuthenticationException::class)
    override fun loadUser(userRequest: OAuth2UserRequest): OAuth2User {
        val provider = userRequest.clientRegistration.registrationId
        val oAuth2User = super.loadUser(userRequest)
        val oAuth2UserInfo = OAuth2UserFactory.getOAuth2UserInfo(provider, oAuth2User.attributes)

        return when (val user = userRepository.findByEmail(oAuth2UserInfo.email)) {
            null -> userService.createOauth2User(oAuth2UserInfo)
            else -> {
                if (user.provider == AuthProvider.LOCAL) {
                    throw ApiException(HttpStatus.BAD_REQUEST.value(), "User already")
                }

                userService.updateOauth2User(user, oAuth2UserInfo)
            }
        }.let {
            UserPrincipal(it, oAuth2User.attributes)
        }
    }
}