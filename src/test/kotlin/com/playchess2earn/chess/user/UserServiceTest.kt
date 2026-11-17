package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.shared.security.oauth2.GoogleOAuth2UserInfo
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
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder


class UserServiceTest {

    private val userRepository = mock(UserRepository::class.java)
    private val tokenRepository = mock(TokenRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val passwordEncoder = mock(PasswordEncoder::class.java)
    private val sessionService = mock(SessionService::class.java)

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
        sessionService = sessionService,
        accountLockProvider = mock(AccountLockProvider::class.java),
        chatMuteProvider = mock(ChatMuteProvider::class.java),
        responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
        onlinePresenceService = mock(OnlinePresenceService::class.java),
        userOnlineVisibilityProvider = mock(UserOnlineVisibilityProvider::class.java),
        userFriendshipProvider = mock(UserFriendshipProvider::class.java),
        userSeatProvider = UserSeatProvider { false },
        userSponsorProvider = UserSponsorProvider { null },
        userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
    )

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(
        id: Long,
        email: String,
        enabled: Boolean = true,
        emailConfirmedAt: Date? = null,
        password: String? = null,
        provider: AuthProvider? = null,
        avatarUrl: String? = null,
    ) = User(
        id = id,
        email = email,
        nickname = "player$id",
        password = password,
        provider = provider,
        roles = listOf(UserRole.USER),
        enabled = enabled,
        emailConfirmedAt = emailConfirmedAt,
        avatarUrl = avatarUrl,
    )

    /** What Google's userinfo endpoint answers for a verified account. */
    private fun google(picture: String? = null) = GoogleOAuth2UserInfo(
        buildMap {
            put("sub", "1234567890")
            put("name", "Alex Example")
            put("given_name", "Alex")
            put("family_name", "Example")
            put("email", "alex@x.com")
            put("email_verified", true)
            picture?.let { put("picture", it) }
        },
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
    fun `create stores the address lower-cased, the way every lookup compares it`() {
        // `Alex@X.com` and `alex@x.com` are one mailbox. Stored as typed, the
        // Google button later opened a second account for the same person
        // instead of linking this one (EG-427).
        given(userRepository.save(nn(any(User::class.java))))
            .willAnswer { (it.arguments[0] as User).copyWithId(1) }
        given(tokenRepository.save(nn(any(Token::class.java))))
            .willReturn(token("tok-123", TokenType.EMAIL_CONFIRM))

        service.create(UserCreateDto(email = " Alex@X.com ", nickname = "alex", password = "Str0ngPass"))

        assertThat(savedUser().email).isEqualTo("alex@x.com")
        verify(userRepository).existsByEmailIgnoreCase("alex@x.com")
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
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(user(1, "alex@x.com"))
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
        given(userRepository.findByEmailIgnoringCase("ghost@x.com")).willReturn(null)

        // Deliberately NOT a throw. A 404 here answered "is this person
        // registered?" for anyone who asked -- an enumeration oracle that
        // /auth/login is careful not to be.
        service.resendConfirmation("ghost@x.com")

        verify(tokenRepository, never()).save(nn(any(Token::class.java)))
        verify(eventPublisher, never()).publishEvent(nn(any()))
    }

    @Test
    fun `resendConfirmation will not re-open a closed account`() {
        given(userRepository.findByEmailIgnoringCase("gone@x.com")).willReturn(user(1, "gone@x.com", enabled = false))

        service.resendConfirmation("gone@x.com")

        verify(eventPublisher, never()).publishEvent(nn(any()))
    }

    @Test
    fun `resendConfirmation does nothing for an already confirmed address`() {
        given(userRepository.findByEmailIgnoringCase("alex@x.com"))
            .willReturn(user(1, "alex@x.com", emailConfirmedAt = Date()))

        service.resendConfirmation("alex@x.com")

        verify(eventPublisher, never()).publishEvent(nn(any()))
    }

    // ---- password reset ----

    @Test
    fun `resetPassword mails the APP route, not the API endpoint`() {
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(user(1, "alex@x.com"))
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
        given(userRepository.findByEmailIgnoringCase("ghost@x.com")).willReturn(null)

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

    @Test
    fun `changePassword revokes every session of the account, so a copied token dies with the old password`() {
        // EG-538. A reset is exactly when the owner expects every other device
        // signed out. The reset itself is not signed in, so no session is kept.
        given(tokenRepository.findByToken("tok"))
            .willReturn(Optional.of(token("tok", TokenType.PASSWORD_RESET)))
        given(userRepository.findById(anyLong())).willReturn(Optional.of(user(1, "alex@x.com")))
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }
        given(passwordEncoder.encode("Str0ngPass")).willReturn("hashed")

        service.changePassword("tok", UserChangePasswordDto(password = "Str0ngPass"))

        verify(sessionService).revokeAll(1)
    }

    @Test
    fun `a refused reset link revokes no session`() {
        given(tokenRepository.findByToken("old")).willReturn(
            Optional.of(
                token("old", TokenType.PASSWORD_RESET, expiresAt = Date(System.currentTimeMillis() - 1_000)),
            ),
        )

        assertThrows(CodedApiException::class.java) {
            service.changePassword("old", UserChangePasswordDto(password = "Str0ngPass"))
        }

        verifyNoInteractions(sessionService)
    }

    @Test
    fun `asking for a reset link revokes no session, since anybody may ask for anybody's`() {
        given(userRepository.findByEmailIgnoringCase("alex@x.com")).willReturn(user(1, "alex@x.com"))
        given(tokenRepository.save(nn(any(Token::class.java))))
            .willReturn(token("tok-9", TokenType.PASSWORD_RESET))

        service.resetPassword("alex@x.com")

        verifyNoInteractions(sessionService)
    }

    // ---- account closure ----

    @Test
    fun `closing an account revokes every session of it`() {
        // EG-538. The tokens of a closed account used to work for ever: neither
        // the filter nor the refresh looks at `enabled`.
        val principal = UserPrincipal(user(1, "alex@x.com"))
        val authentication = UsernamePasswordAuthenticationToken(principal, "", principal.authorities)

        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }
        SecurityContextHolder.getContext().authentication = authentication

        try {
            service.delete(authentication)
        } finally {
            SecurityContextHolder.clearContext()
        }

        verify(sessionService).revokeAll(1)
    }

    // ---- Google linking ----

    @Test
    fun `updateOauth2User confirms an unconfirmed password account on Google's word`() {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        val local = user(1, "alex@x.com", password = "hashed", provider = AuthProvider.LOCAL)

        val linked = service.updateOauth2User(local, google())

        // This is the link: the account was unusable (login refuses a null
        // emailConfirmedAt) and Google's verification is at least as strong as
        // our own confirmation mail.
        assertThat(linked.emailConfirmedAt).isNotNull()
        assertThat(linked).isSameAs(savedUser())
    }

    @Test
    fun `updateOauth2User keeps the password and the origin of a confirmed password account`() {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        // The confirmation link proved the inbox, so whoever set this password
        // owned the address: it stays, and there is no pending link to retire.
        val linked = service.updateOauth2User(
            user(1, "alex@x.com", password = "hashed", provider = AuthProvider.LOCAL, emailConfirmedAt = Date(1_000)),
            google(),
        )

        assertThat(linked.password).isEqualTo("hashed")
        assertThat(linked.provider).isEqualTo(AuthProvider.LOCAL)
        verify(tokenRepository, never()).deleteByUserIdAndType(1, TokenType.EMAIL_CONFIRM)
    }

    @Test
    fun `updateOauth2User drops the password nobody proved they own when it links an unconfirmed account`() {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        // The pre-account hijack: a stranger signs up on the victim's address
        // with a password of their choosing and never confirms; the victim then
        // arrives through Google. Linking confirms the address -- and with the
        // password kept, the stranger could now sign in to the victim's account.
        // Nothing proves who set it, so it goes; the owner can set one through
        // the reset link, which lands in the inbox only they control.
        val linked = service.updateOauth2User(
            user(1, "alex@x.com", password = "hashed", provider = AuthProvider.LOCAL, emailConfirmedAt = null),
            google(),
        )

        assertThat(linked.password).isNull()
        assertThat(linked.emailConfirmedAt).isNotNull()
        assertThat(linked.provider).isEqualTo(AuthProvider.LOCAL)
    }

    @Test
    fun `updateOauth2User retires the pending confirmation link when it links an unconfirmed account`() {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        service.updateOauth2User(
            user(1, "alex@x.com", password = "hashed", provider = AuthProvider.LOCAL, emailConfirmedAt = null),
            google(),
        )

        // Google's word replaced the link, so the link has nothing left to prove.
        verify(tokenRepository).deleteByUserIdAndType(1, TokenType.EMAIL_CONFIRM)
    }

    @Test
    fun `updateOauth2User keeps an existing confirmation timestamp`() {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        val confirmedAt = Date(1_000)

        val linked = service.updateOauth2User(
            user(1, "alex@x.com", emailConfirmedAt = confirmedAt, provider = AuthProvider.GOOGLE),
            google(),
        )

        assertThat(linked.emailConfirmedAt).isEqualTo(confirmedAt)
    }

    @Test
    fun `updateOauth2User takes Google's picture when the player has no avatar`() {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        val linked = service.updateOauth2User(
            user(1, "alex@x.com", provider = AuthProvider.LOCAL),
            google(picture = "https://lh3.googleusercontent.com/a/photo"),
        )

        assertThat(linked.avatarUrl).isEqualTo("https://lh3.googleusercontent.com/a/photo")
    }

    @Test
    fun `updateOauth2User never overwrites an avatar the player chose`() {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        val linked = service.updateOauth2User(
            user(1, "alex@x.com", provider = AuthProvider.LOCAL, avatarUrl = "https://cdn.playchess2earn.com/a/mine.png"),
            google(picture = "https://lh3.googleusercontent.com/a/photo"),
        )

        assertThat(linked.avatarUrl).isEqualTo("https://cdn.playchess2earn.com/a/mine.png")
    }

    // ---- Google sign-up ----

    /** Google's userinfo for a sign-up: what every grant carries, plus [claims]. */
    private fun googleSignUp(vararg claims: Pair<String, Any>) =
        GoogleOAuth2UserInfo(mapOf("sub" to "1", "email" to "alex@x.com", "email_verified" to true, *claims))

    private fun signUpThroughGoogle(info: GoogleOAuth2UserInfo): User {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] as User }

        service.createOauth2User(info)

        return savedUser()
    }

    @Test
    fun `createOauth2User stores the address lower-cased`() {
        val saved = signUpThroughGoogle(googleSignUp("name" to "Alex", "email" to "Alex@X.com"))

        assertThat(saved.email).isEqualTo("alex@x.com")
    }

    @Test
    fun `a Google name nobody holds is the nickname`() {
        assertThat(signUpThroughGoogle(googleSignUp("name" to "Alex Example")).nickname).isEqualTo("Alex Example")
    }

    @Test
    fun `a Google name somebody holds gets a suffix instead of failing the sign-up`() {
        // Display names are not unique in the world: the second "Alex" to sign
        // up with Google used to die on the unique index, a 500 inside the
        // security filter chain (EG-428).
        given(userRepository.existsByNicknameIgnoreCase("Alex")).willReturn(true)

        val nickname = signUpThroughGoogle(googleSignUp("name" to "Alex")).nickname

        assertThat(nickname).startsWith("Alex").hasSize("Alex".length + 4)
    }

    @Test
    fun `a long Google name is cut to leave room for a suffix`() {
        // A nickname may have 16 characters; 12 of a name plus a 4-character
        // suffix still fit. Runs of whitespace count as one space.
        val nickname = signUpThroughGoogle(googleSignUp("name" to " Alexandra   Konstantinopolskaya ")).nickname

        assertThat(nickname).isEqualTo("Alexandra Ko")
    }

    @Test
    fun `a declined profile scope starts as a placeholder, never as the e-mail`() {
        // Without the `profile` scope Google sends no name. The address is
        // private here, so its local part is no nickname either.
        val nickname = signUpThroughGoogle(googleSignUp()).nickname

        assertThat(nickname).isEqualTo("player")
    }

    @Test
    fun `a derived nickname somebody holds gets a suffix, a free one is kept`() {
        given(userRepository.existsByNicknameIgnoreCase("0xf39f2266")).willReturn(true)

        assertThat(service.availableNickname("0xf39f2266")).startsWith("0xf39f2266").hasSize(14)
        assertThat(service.availableNickname("0xabcd1234")).isEqualTo("0xabcd1234")
    }
}
