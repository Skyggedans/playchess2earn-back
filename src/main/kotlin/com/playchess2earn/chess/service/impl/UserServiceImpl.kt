package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.dto.*
import com.playchess2earn.chess.entity.Token
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.entity.copy
import com.playchess2earn.chess.enums.AuthProvider
import com.playchess2earn.chess.enums.UserRole
import com.playchess2earn.chess.event.SendEmailEvent
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.mapper.UserMapper
import com.playchess2earn.chess.repository.TokenRepository
import com.playchess2earn.chess.repository.UserRepository
import com.playchess2earn.chess.security.UserPrincipal
import com.playchess2earn.chess.security.jwt.JwtProvider
import com.playchess2earn.chess.security.oauth2.OAuth2UserInfo
import com.playchess2earn.chess.service.FileService
import com.playchess2earn.chess.service.UserService
import com.playchess2earn.chess.util.FileUtil
import org.springframework.cache.annotation.Cacheable
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile
import java.util.*

@Service
class UserServiceImpl(
    private val userRepository: UserRepository,
    private val tokenRepository: TokenRepository,
    private val passwordEncoder: PasswordEncoder,
    private val userMapper: UserMapper,
    private val eventPublisher: ApplicationEventPublisher,
    private val fileService: FileService,
    private val jwtProvider: JwtProvider
) : UserService {
    override fun loadUserByEmail(email: String): User {
        return userRepository
            .findByEmail(email)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "User not found")
    }

    @Cacheable(value = ["users_cache"], key = "#email")
    override fun getByEmail(email: String): UserDto =
        userMapper.mapToDto(
            userRepository
                .findByEmail(email)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "User not found")
        )

    override fun getUser(nickname: String): UserDto =
        userMapper.mapToDto(
            userRepository
                .findByNickname(nickname)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "User not found")
        )

    override fun getCurrentUser(authentication: Authentication): UserDto {
        if (authentication.principal is String) {
            return UserDto(email = authentication.principal as String,
                nickname = authentication.principal as String,
                enabled = true,
                roles = authentication.authorities.map { grantedAuthority ->
                    UserRole.valueOf(grantedAuthority.authority)
                })
        }

        val user = getAuthenticatedUser(authentication)
        val userDto = userMapper.mapToDto(user)

        return userDto.copy(roles = user.roles)
    }

    @Transactional
    override fun createOauth2User(oAuth2UserInfo: OAuth2UserInfo): User {
        val attributes = oAuth2UserInfo.attributes

        return User(
            email = oAuth2UserInfo.email,
            nickname = oAuth2UserInfo.name!!,
            provider = AuthProvider.GOOGLE,
            roles = listOf(UserRole.USER)
        )
            .let {
                if (attributes.containsKey("picture")) {
                    it.copy(
                        avatarUrl = attributes["picture"] as? String
                    )
                } else {
                    it
                }
            }
            .let {
                userRepository.save(it)
            }
    }

    @Transactional
    override fun updateOauth2User(user: User, oAuth2UserInfo: OAuth2UserInfo): User =
        userRepository.save(user)

    @Transactional
    override fun create(createDto: UserCreateDto) {
        val user = User(
            email = createDto.email,
            nickname = createDto.nickname,
            password = passwordEncoder.encode(createDto.password),
            provider = AuthProvider.LOCAL,
            roles = listOf(UserRole.USER),
            enabled = true // TODO: remove before commit
        )
            .let {
                userRepository.save(it)
            }

        val token = tokenRepository.save(Token(user))

        EmailDto(
            recipient = user.email,
            subject = "Confirm your account on PlayChess2earn",
            url = "/emailconfirm/" + token.token,
            templateName = "registration"
        )
            .also {
                eventPublisher.publishEvent(SendEmailEvent(it))
            }
    }

    @Transactional
    override fun update(authentication: Authentication, updateDto: UserUpdateDto): UserDto {
        val authenticatedUser = getAuthenticatedUser(authentication)

        return authenticatedUser
            .copy(
                nickname = updateDto.nickname!!,
                country = updateDto.country,
                bio = updateDto.bio,
                firstName = updateDto.firstName,
                lastName = updateDto.lastName
            )
            .let {
                userRepository.save(it)
            }
            .let {
                userMapper.mapToDto(it)
            }
    }

    @Transactional
    override fun delete(authentication: Authentication) {
        val authenticatedUser = getAuthenticatedUser(authentication)

        userRepository.save(
            authenticatedUser.copy(
                enabled = false
            )
        )

        SecurityContextHolder.getContext().authentication.isAuthenticated = false
    }

    @Transactional
    override fun confirm(token: String) {
        val existsToken = tokenRepository.findByToken(token).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Token not found")
        }

        val user = userRepository.findById(existsToken.userId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User not found")
        }

        userRepository.save(
            user.copy(
                enabled = true
            )
        )

        tokenRepository.deleteById(existsToken.id!!)
    }

    @Transactional
    override fun resetPassword(email: String) {
        val user = userRepository
            .findByEmail(email)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "User not found")

        val token = tokenRepository.save(Token(user))

        EmailDto(
            recipient = user.email,
            subject = "Change password your account on PlayChess2earn",
            url = "/user/password/change?token=" + token.token,
            templateName = "reset-password"
        )
            .also {
                eventPublisher.publishEvent(SendEmailEvent(it))
            }
    }

    @Transactional
    override fun changePassword(token: String, changePasswordDto: UserChangePasswordDto) {
        val token = tokenRepository.findByToken(token).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Token not found")
        }

        if (!Date(System.currentTimeMillis() - 3600 * 1000).before(token.createdAt)) {
            throw ApiException(HttpStatus.NOT_FOUND, "Token expired")
        }

        val user = userRepository.findById(token.userId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User not found")
        }

        userRepository.save(
            user.copy(
                password = passwordEncoder.encode(changePasswordDto.password)
            )
        )

        tokenRepository.deleteById(token.id!!)
    }

    override fun getAvatar(nickname: String): UserAvatarDto =
        userMapper
            .mapToDto(
                userRepository.findByNickname(nickname) ?: throw ApiException(
                    HttpStatus.NOT_FOUND, "User not found"
                )
            )
            .let {
                UserAvatarDto(it.avatarUrl)
            }

    override fun getCurrentAvatar(authentication: Authentication): UserAvatarDto =
        UserAvatarDto(getAuthenticatedUser(authentication).avatarUrl)

    override fun uploadAvatar(authentication: Authentication, file: MultipartFile): UserAvatarDto {
        val user = getAuthenticatedUser(authentication)
        val oldFileName = user.avatarUrl?.let { FileUtil.fileNameFromUrl(it) }

        val fileUrl = fileService
            .uploadFile(file)
            .let { fileName ->
                fileService.getFileUrl(fileName)
            }

        userRepository.save(
            user.copy(
                avatarUrl = fileUrl
            )
        )

        oldFileName?.let { fileService.deleteFile(it) }

        return UserAvatarDto(fileUrl)
    }

    override fun deleteAvatar(authentication: Authentication) {
        val user = getAuthenticatedUser(authentication)
        val fileName = user.avatarUrl?.let { FileUtil.fileNameFromUrl(it) }

        userRepository.save(
            user.copy(
                avatarUrl = null
            )
        )

        fileName?.let { fileService.deleteFile(it) }
    }

    override fun getAuthenticatedUser(authentication: Authentication): User {
        if (!authentication.isAuthenticated) {
            throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
        }

        return when (val principal = authentication.principal) {
            is String -> User(
                email = principal,
                nickname = principal,
                provider = AuthProvider.LOCAL,
                roles = authentication.authorities.map { grantedAuthority ->
                    UserRole.valueOf(grantedAuthority.authority)
                }
            )

            is UserPrincipal -> principal.user

            else -> throw ApiException(HttpStatus.FORBIDDEN, "Invalid principal")
        }
    }

    override fun updateRefreshToken(tokenDto: TokenDto): TokenDto {
        val oldAccessToken = tokenDto.accessToken
        val oldRefreshToken = tokenDto.refreshToken

        if (!jwtProvider.validateToken(oldRefreshToken)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Invalid refresh token")
        }

        val authentication = jwtProvider.getAuthenticationExpiredToken(oldAccessToken)
        val accessToken = jwtProvider.createAccessToken(authentication)
        val refreshToken = jwtProvider.createRefreshToken()

        return TokenDto(accessToken, refreshToken)
    }
}