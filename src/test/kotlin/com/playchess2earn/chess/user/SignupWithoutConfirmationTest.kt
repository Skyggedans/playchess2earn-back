package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.UserCreateDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.crypto.password.PasswordEncoder

/**
 * Signing up with the e-mail confirmation switched off (EG-726).
 *
 * While the stand is tested by hand, an account must be usable the moment it
 * is created. `auth.email-confirmation-required=false` stamps a new account
 * confirmed and sends no link; the default, true, is what `UserServiceTest`
 * pins: open but unconfirmed, with the link in the mail.
 */
class SignupWithoutConfirmationTest {
    private val userRepository = mock(UserRepository::class.java)

    private val tokenRepository = mock(TokenRepository::class.java)

    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private val service =
        UserService(
            userRepository = userRepository,
            tokenRepository = tokenRepository,
            passwordEncoder = mock(PasswordEncoder::class.java),
            userMapper = mock(UserMapper::class.java),
            eventPublisher = eventPublisher,
            fileService = mock(FileService::class.java),
            jwtProvider = mock(JwtProvider::class.java),
            userGameStatsProvider = mock(UserGameStatsProvider::class.java),
            userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java),
            sessionService = mock(SessionService::class.java),
            accountLockProvider = mock(AccountLockProvider::class.java),
            chatMuteProvider = mock(ChatMuteProvider::class.java),
            responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
            onlinePresenceService = mock(OnlinePresenceService::class.java),
            userOnlineVisibilityProvider = mock(UserOnlineVisibilityProvider::class.java),
            userFriendshipProvider = mock(UserFriendshipProvider::class.java),
            userSeatProvider = UserSeatProvider { false },
            userSponsorProvider = UserSponsorProvider { null },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
            signupProperties = SignupProperties(emailConfirmationRequired = false),
        )

    @Test
    fun `a new account is confirmed at once, and no link is mailed`() {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        service.create(UserCreateDto(email = "alex@x.com", nickname = "alex", password = "Str0ngPass"))

        val saved = ArgumentCaptor.forClass(User::class.java)
        verify(userRepository).save(nn(saved.capture()))

        assertThat(saved.value.emailConfirmedAt).isNotNull()
        verifyNoInteractions(tokenRepository, eventPublisher)
    }

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
