package com.playchess2earn.chess.service

import com.playchess2earn.chess.dto.*
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.security.oauth2.OAuth2UserInfo
import org.springframework.security.core.Authentication
import org.springframework.web.multipart.MultipartFile

interface UserService {
    fun loadUserByEmail(email: String): User
    fun getByEmail(email: String): UserDto
    fun getUser(nickname: String): UserDto
    fun getCurrentUser(authentication: Authentication): UserDto
    fun createOauth2User(oAuth2UserInfo: OAuth2UserInfo): User
    fun updateOauth2User(user: User, oAuth2UserInfo: OAuth2UserInfo): User
    fun create(createDto: UserCreateDto)
    fun update(authentication: Authentication, updateDto: UserUpdateDto): UserDto
    fun delete(authentication: Authentication)
    fun confirm(token: String)
    fun resetPassword(email: String)
    fun changePassword(token: String, changePasswordDto: UserChangePasswordDto)
    fun getAvatar(nickname: String): UserAvatarDto
    fun getCurrentAvatar(authentication: Authentication): UserAvatarDto
    fun uploadAvatar(authentication: Authentication, file: MultipartFile): UserAvatarDto
    fun deleteAvatar(authentication: Authentication)
    fun getAuthenticatedUser(authentication: Authentication): User
    fun updateRefreshToken(tokenDto: TokenDto): TokenDto
}