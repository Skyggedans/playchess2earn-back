package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder


class UserServiceTest {

    private val userRepository = mock(UserRepository::class.java)
    private val tokenRepository = mock(TokenRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private val service = UserService(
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
    )

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long, email: String, enabled: Boolean = false) =
        User(id = id, email = email, nickname = "player$id", roles = listOf(UserRole.USER), enabled = enabled)

    @Test
    fun `resendConfirmation issues a fresh token and publishes a registration email to the emailconfirm route`() {
        given(userRepository.findByEmail("alex@x.com")).willReturn(user(1, "alex@x.com"))
        given(tokenRepository.save(nn(any(Token::class.java))))
            .willReturn(Token(id = 5, token = "tok-123", userId = 1))

        service.resendConfirmation("alex@x.com")

        verify(tokenRepository).save(nn(any(Token::class.java)))

        val captor = ArgumentCaptor.forClass(SendEmailEvent::class.java)

        verify(eventPublisher).publishEvent(nn(captor.capture()))

        val email = captor.value.email

        assertThat(email.recipient).isEqualTo("alex@x.com")
        assertThat(email.templateName).isEqualTo("registration")
        assertThat(email.url).isEqualTo("/emailconfirm/tok-123")
    }

    @Test
    fun `resendConfirmation for an unknown e-mail is a 404 and sends nothing`() {
        given(userRepository.findByEmail("ghost@x.com")).willReturn(null)

        val ex = assertThrows(ApiException::class.java) {
            service.resendConfirmation("ghost@x.com")
        }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        verify(tokenRepository, never()).save(nn(any(Token::class.java)))
        verify(eventPublisher, never()).publishEvent(nn(any()))
    }
}
