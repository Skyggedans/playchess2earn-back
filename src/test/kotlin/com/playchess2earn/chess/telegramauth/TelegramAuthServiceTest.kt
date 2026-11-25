package com.playchess2earn.chess.telegramauth

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.AuthProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import java.time.Instant
import java.util.Date


class TelegramAuthServiceTest {

    private val botToken = "123456:TEST-token"

    private val userService = mock(UserService::class.java)
    private val telegramAccountRepository = mock(UserTelegramAccountRepository::class.java)
    private val sessionService = mock(SessionService::class.java)
    private val jwtProvider = mock(JwtProvider::class.java)
    private val request = mock(HttpServletRequest::class.java)

    private fun service(token: String = botToken) =
        TelegramAuthService(
            userService = userService,
            telegramAccountRepository = telegramAccountRepository,
            sessionService = sessionService,
            jwtProvider = jwtProvider,
            properties = TelegramAuthProperties(botToken = token),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun initData(user: String = SignedInitData.userJson()) =
        SignedInitData.of(botToken, Instant.now().minusSeconds(30), user)

    private fun user(
        id: Long,
        enabled: Boolean = true,
    ) = User(
        id = id,
        email = "424242@telegram.playinchess.invalid",
        nickname = "ann_lee",
        provider = AuthProvider.TELEGRAM,
        roles = listOf(UserRole.USER),
        enabled = enabled,
        emailConfirmedAt = Date(),
    )

    private fun stubTokens() {
        given(sessionService.create(anyLong(), nn(any(HttpServletRequest::class.java)))).willReturn("session-1")
        given(jwtProvider.createAccessToken(nn(any(Authentication::class.java)), anyString())).willReturn("access")
        given(jwtProvider.createRefreshToken(anyString(), anyInt())).willReturn("refresh")
    }

    @Test
    fun `an unknown Telegram user gets an account named after their username and linked to their id`() {
        stubTokens()
        given(telegramAccountRepository.findByTelegramId(424242L)).willReturn(null)
        given(userService.availableNickname("ann_lee")).willReturn("ann_lee")
        given(userService.createTelegramUser(anyString(), anyString())).willReturn(user(7))

        val tokens = service().signIn(initData(), request)

        assertThat(tokens.accessToken).isEqualTo("access")
        assertThat(tokens.refreshToken).isEqualTo("refresh")
        verify(userService).createTelegramUser("424242@telegram.playinchess.invalid", "ann_lee")

        val linked = ArgumentCaptor.forClass(UserTelegramAccount::class.java)
        verify(telegramAccountRepository).save(linked.capture())
        assertThat(linked.value.userId).isEqualTo(7L)
        assertThat(linked.value.telegramId).isEqualTo(424242L)
    }

    @Test
    fun `a Telegram user without a username is named after their first name`() {
        stubTokens()
        given(telegramAccountRepository.findByTelegramId(424242L)).willReturn(null)
        given(userService.availableNickname("Ann")).willReturn("Ann")
        given(userService.createTelegramUser(anyString(), anyString())).willReturn(user(7))

        service().signIn(initData(SignedInitData.userJson(username = null)), request)

        verify(userService).createTelegramUser("424242@telegram.playinchess.invalid", "Ann")
    }

    @Test
    fun `a known Telegram user signs in to the account already linked, and no second one is made`() {
        stubTokens()
        given(telegramAccountRepository.findByTelegramId(424242L))
            .willReturn(UserTelegramAccount(id = 3, userId = 7, telegramId = 424242L, linkedAt = Date(0)))
        given(userService.findById(7L)).willReturn(user(7))

        val tokens = service().signIn(initData(), request)

        assertThat(tokens.accessToken).isEqualTo("access")
        verify(userService, never()).createTelegramUser(anyString(), anyString())
        verify(sessionService).create(7L, request)
    }

    @Test
    fun `a closed account is told so and gets no session`() {
        given(telegramAccountRepository.findByTelegramId(424242L))
            .willReturn(UserTelegramAccount(id = 3, userId = 7, telegramId = 424242L, linkedAt = Date(0)))
        given(userService.findById(7L)).willReturn(user(7, enabled = false))

        val ex = assertThrows(CodedApiException::class.java) { service().signIn(initData(), request) }

        assertThat(ex.code).isEqualTo(ApiErrorCode.ACCOUNT_DISABLED)
        verifyNoInteractions(sessionService)
    }

    @Test
    fun `initData that does not verify is a 401 and touches nothing`() {
        val forged = SignedInitData.of("999:other", Instant.now(), SignedInitData.userJson())

        val ex = assertThrows(ApiException::class.java) { service().signIn(forged, request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
        verifyNoInteractions(telegramAccountRepository, userService, sessionService)
    }

    @Test
    fun `without a bot token Telegram sign-in is not available`() {
        val ex = assertThrows(ApiException::class.java) { service(token = "").signIn(initData(), request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        verifyNoInteractions(telegramAccountRepository, userService, sessionService)
    }
}
