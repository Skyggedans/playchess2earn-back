package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.UserChangePasswordDto
import com.playchess2earn.chess.user.dto.UserCreateDto
import java.util.Date
import java.util.Optional
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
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
    private val passwordEncoder = mock(PasswordEncoder::class.java)

    private val service = UserService(
        userRepository = userRepository,
        tokenRepository = tokenRepository,
        passwordEncoder = passwordEncoder,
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
    )

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(
        id: Long,
        email: String,
        enabled: Boolean = true,
        emailConfirmedAt: Date? = null,
    ) = User(
        id = id,
        email = email,
        nickname = "player$id",
        roles = listOf(UserRole.USER),
        enabled = enabled,
        emailConfirmedAt = emailConfirmedAt,
    )

    private fun token(
        value: String,
        type: TokenType,
        expiresAt: Date = Date(System.currentTimeMillis() + 60_000),
    ) = Token(id = 5, token = value, userId = 1, type = type, expiresAt = expiresAt)

    /** `User.copy` cannot change the id, and save() is what assigns one. */
    private fun User.copyWithId(id: Long) = User(
        id = id,
        email = email,
        nickname = nickname,
        password = password,
        provider = provider,
        roles = roles,
        enabled = enabled,
        emailConfirmedAt = emailConfirmedAt,
    )

    private fun savedUser(): User {
        val captor = ArgumentCaptor.forClass(User::class.java)

        verify(userRepository).save(nn(captor.capture()))

        return captor.value
    }

    private fun publishedEmail() = ArgumentCaptor.forClass(SendEmailEvent::class.java).let {
        verify(eventPublisher).publishEvent(nn(it.capture()))

        it.value.email
    }

    // ---- sign-up ----

    @Test
    fun `create registers an OPEN but UNCONFIRMED account and mails a confirmation link`() {
        // Echo the entity back WITH an id, the way a real save() does -- the
        // confirmation mail is addressed off the persisted row.
        given(userRepository.save(nn(any(User::class.java))))
            .willAnswer { (it.arguments[0] as User).copyWithId(1) }
        given(tokenRepository.save(nn(any(Token::class.java))))
            .willReturn(token("tok-123", TokenType.EMAIL_CONFIRM))

        service.create(UserCreateDto(email = "alex@x.com", nickname = "alex", password = "Str0ngPass"))

        val saved = savedUser()

        assertThat(saved.enabled).isTrue()
        // The whole point of the change: verification is now enforceable because
        // a fresh sign-up is NOT pre-confirmed.
        assertThat(saved.emailConfirmedAt).isNull()

        val email = publishedEmail()

        assertThat(email.templateName).isEqualTo("registration")
        assertThat(email.url).isEqualTo("/emailconfirm/tok-123")
    }

    @Test
    fun `create refuses a taken e-mail with a 409 and a machine code, before touching the database`() {
        given(userRepository.existsByEmailIgnoreCase("alex@x.com")).willReturn(true)

        val ex = assertThrows(CodedApiException::class.java) {
            service.create(UserCreateDto(email = "alex@x.com", nickname = "alex", password = "Str0ngPass"))
        }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(ex.code).isEqualTo(ApiErrorCode.EMAIL_TAKEN)
        verify(userRepository, never()).save(nn(any(User::class.java)))
        verify(eventPublisher, never()).publishEvent(nn(any()))
    }

    @Test
    fun `create refuses a taken nickname with its own code, so the client can blame the right field`() {
        given(userRepository.existsByEmailIgnoreCase("new@x.com")).willReturn(false)
        given(userRepository.existsByNicknameIgnoreCase("alex")).willReturn(true)

        val ex = assertThrows(CodedApiException::class.java) {
            service.create(UserCreateDto(email = "new@x.com", nickname = "alex", password = "Str0ngPass"))
        }

        assertThat(ex.code).isEqualTo(ApiErrorCode.NICKNAME_TAKEN)
        verify(userRepository, never()).save(nn(any(User::class.java)))
    }

    // ---- confirmation ----

    @Test
    fun `confirm stamps emailConfirmedAt and spends the token`() {
        given(tokenRepository.findByToken("tok"))
            .willReturn(Optional.of(token("tok", TokenType.EMAIL_CONFIRM)))
        given(userRepository.findById(1)).willReturn(Optional.of(user(1, "alex@x.com")))
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        service.confirm("tok")

        assertThat(savedUser().emailConfirmedAt).isNotNull()
        verify(tokenRepository).deleteById(5)
    }

    @Test
    fun `confirm reports an expired link as GONE, so the client can offer a fresh one`() {
        given(tokenRepository.findByToken("old")).willReturn(
            Optional.of(
                token("old", TokenType.EMAIL_CONFIRM, expiresAt = Date(System.currentTimeMillis() - 1_000)),
            ),
        )

        val ex = assertThrows(CodedApiException::class.java) { service.confirm("old") }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.GONE)
        assertThat(ex.code).isEqualTo(ApiErrorCode.TOKEN_EXPIRED)
        verify(userRepository, never()).save(nn(any(User::class.java)))
    }

    @Test
    fun `a password-reset token cannot be spent as an e-mail confirmation`() {
        given(tokenRepository.findByToken("reset"))
            .willReturn(Optional.of(token("reset", TokenType.PASSWORD_RESET)))

        val ex = assertThrows(CodedApiException::class.java) { service.confirm("reset") }

        assertThat(ex.code).isEqualTo(ApiErrorCode.TOKEN_INVALID)
        verify(userRepository, never()).save(nn(any(User::class.java)))
    }

    // ---- resend ----

    @Test
    fun `resendConfirmation retires the previous token and mails a new link`() {
        given(userRepository.findByEmail("alex@x.com")).willReturn(user(1, "alex@x.com"))
        given(tokenRepository.save(nn(any(Token::class.java))))
            .willReturn(token("tok-123", TokenType.EMAIL_CONFIRM))

        service.resendConfirmation("alex@x.com")

        verify(tokenRepository).deleteByUserIdAndType(1, TokenType.EMAIL_CONFIRM)

        val email = publishedEmail()

        assertThat(email.recipient).isEqualTo("alex@x.com")
        assertThat(email.templateName).isEqualTo("registration")
        assertThat(email.url).isEqualTo("/emailconfirm/tok-123")
    }

    @Test
    fun `resendConfirmation is silent for an unknown e-mail rather than a 404`() {
        given(userRepository.findByEmail("ghost@x.com")).willReturn(null)

        // Deliberately NOT a throw. A 404 here answered "is this person
        // registered?" for anyone who asked -- an enumeration oracle that
        // /auth/login is careful not to be.
        service.resendConfirmation("ghost@x.com")

        verify(tokenRepository, never()).save(nn(any(Token::class.java)))
        verify(eventPublisher, never()).publishEvent(nn(any()))
    }

    @Test
    fun `resendConfirmation will not re-open a closed account`() {
        given(userRepository.findByEmail("gone@x.com")).willReturn(user(1, "gone@x.com", enabled = false))

        service.resendConfirmation("gone@x.com")

        verify(eventPublisher, never()).publishEvent(nn(any()))
    }

    @Test
    fun `resendConfirmation does nothing for an already confirmed address`() {
        given(userRepository.findByEmail("alex@x.com"))
            .willReturn(user(1, "alex@x.com", emailConfirmedAt = Date()))

        service.resendConfirmation("alex@x.com")

        verify(eventPublisher, never()).publishEvent(nn(any()))
    }

    // ---- password reset ----

    @Test
    fun `resetPassword mails the APP route, not the API endpoint`() {
        given(userRepository.findByEmail("alex@x.com")).willReturn(user(1, "alex@x.com"))
        given(tokenRepository.save(nn(any(Token::class.java))))
            .willReturn(token("tok-9", TokenType.PASSWORD_RESET))

        service.resetPassword("alex@x.com")

        val email = publishedEmail()

        assertThat(email.templateName).isEqualTo("reset-password")
        // It used to be "/user/password/change?token=" -- a POST endpoint, so the
        // link in the e-mail could never complete a reset.
        assertThat(email.url).isEqualTo("/reset-password/tok-9")
    }

    @Test
    fun `resetPassword is silent for an unknown e-mail`() {
        given(userRepository.findByEmail("ghost@x.com")).willReturn(null)

        service.resetPassword("ghost@x.com")

        verify(eventPublisher, never()).publishEvent(nn(any()))
    }

    @Test
    fun `changePassword rejects a confirmation token used as a reset token`() {
        given(tokenRepository.findByToken("confirm"))
            .willReturn(Optional.of(token("confirm", TokenType.EMAIL_CONFIRM)))

        val ex = assertThrows(CodedApiException::class.java) {
            service.changePassword("confirm", UserChangePasswordDto(password = "Str0ngPass"))
        }

        assertThat(ex.code).isEqualTo(ApiErrorCode.TOKEN_INVALID)
        verify(userRepository, never()).save(nn(any(User::class.java)))
    }

    @Test
    fun `changePassword rejects an expired reset token as GONE`() {
        given(tokenRepository.findByToken("old")).willReturn(
            Optional.of(
                token("old", TokenType.PASSWORD_RESET, expiresAt = Date(System.currentTimeMillis() - 1_000)),
            ),
        )

        val ex = assertThrows(CodedApiException::class.java) {
            service.changePassword("old", UserChangePasswordDto(password = "Str0ngPass"))
        }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.GONE)
        assertThat(ex.code).isEqualTo(ApiErrorCode.TOKEN_EXPIRED)
    }

    @Test
    fun `changePassword stores an encoded password and spends the token`() {
        given(tokenRepository.findByToken("tok"))
            .willReturn(Optional.of(token("tok", TokenType.PASSWORD_RESET)))
        given(userRepository.findById(anyLong())).willReturn(Optional.of(user(1, "alex@x.com")))
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }
        given(passwordEncoder.encode("Str0ngPass")).willReturn("hashed")

        service.changePassword("tok", UserChangePasswordDto(password = "Str0ngPass"))

        assertThat(savedUser().password).isEqualTo("hashed")
        verify(tokenRepository).deleteById(5)
    }
}
