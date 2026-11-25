package com.playchess2earn.chess.telegramauth

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.user.dto.TokenDto
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.Date

/**
 * Sign-in and sign-up inside the Telegram Mini App (EG-848).
 *
 * The Mini App posts the `initData` Telegram launched it with. A known
 * Telegram id signs in to its account; an unknown one gets a new account. As
 * with the wallet, the branch is invisible: opening the app is all a player
 * does. Such an account plays free only -- see `GeoGuard`.
 */
@Service
class TelegramAuthService(
    private val userService: UserService,
    private val telegramAccountRepository: UserTelegramAccountRepository,
    private val sessionService: SessionService,
    private val jwtProvider: JwtProvider,
    private val properties: TelegramAuthProperties,
) {
    @Transactional
    fun signIn(
        initData: String,
        request: HttpServletRequest,
    ): TokenDto {
        if (!properties.enabled) {
            throw ApiException(HttpStatus.NOT_FOUND, "Telegram sign-in is not available")
        }

        val telegramUser =
            TelegramInitData.verify(initData, properties.botToken, Instant.now(), properties.maxAge)
                ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Telegram sign-in was not accepted")

        val existing = telegramAccountRepository.findByTelegramId(telegramUser.id)

        val user =
            if (existing == null) {
                register(telegramUser)
            } else {
                val owner =
                    userService.findById(existing.userId)
                        ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Telegram sign-in was not accepted")

                // A closed account stays closed: its Telegram id stays linked,
                // so it never reaches [register] either (EG-540).
                if (!owner.enabled) throw CodedApiException.accountClosed()

                telegramAccountRepository.save(
                    UserTelegramAccount(
                        id = existing.id,
                        userId = existing.userId,
                        telegramId = existing.telegramId,
                        linkedAt = existing.linkedAt,
                        lastUsedAt = Date(),
                    ),
                )

                owner
            }

        return issueTokens(user, request)
    }

    private fun register(telegramUser: TelegramInitData.TelegramUser): User {
        val user =
            userService.createTelegramUser(
                email = "${telegramUser.id}@${properties.syntheticEmailDomain}",
                nickname = userService.availableNickname(nicknameStem(telegramUser)),
            )

        telegramAccountRepository.save(
            UserTelegramAccount(
                userId = user.id!!,
                telegramId = telegramUser.id,
                linkedAt = Date(),
                lastUsedAt = Date(),
            ),
        )

        return user
    }

    /**
     * The Telegram username, else the first name, cut so a collision suffix
     * still fits a nickname's 16 characters; a placeholder when neither is
     * usable. The player can rename in the settings.
     */
    private fun nicknameStem(telegramUser: TelegramInitData.TelegramUser): String =
        listOfNotNull(telegramUser.username, telegramUser.firstName)
            .map { it.replace(WHITESPACE, " ").trim().take(UserService.DERIVED_NICKNAME_MAX).trim() }
            .firstOrNull { it.length >= UserService.NICKNAME_MIN_LENGTH }
            ?: UserService.NICKNAME_PLACEHOLDER

    /** The same token pair `/auth/login` returns; see `WalletAuthService.issueTokens`. */
    private fun issueTokens(
        user: User,
        request: HttpServletRequest,
    ): TokenDto {
        val principal = UserPrincipal(user)
        val authentication = UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
        val sessionId = sessionService.create(user.id!!, request)

        return TokenDto(
            jwtProvider.createAccessToken(authentication, sessionId),
            jwtProvider.createRefreshToken(sessionId),
        )
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}
