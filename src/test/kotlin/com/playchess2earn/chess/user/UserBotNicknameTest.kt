package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.UserCreateDto
import com.playchess2earn.chess.user.dto.UserUpdateDto
import jakarta.validation.Validation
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.crypto.password.PasswordEncoder

/**
 * `bot_` is the bots' prefix (EG-882): a person may not sign up or rename to
 * a nickname that starts with it, in any case, or nobody could tell a bot by
 * its name. A name derived at an OAuth, wallet or Telegram sign-up falls back
 * to the placeholder instead. Somebody who already holds such a name keeps
 * it; only new ones are refused.
 */
class UserBotNicknameTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "anna", roles = listOf(UserRole.USER), enabled = true)

    private val userRepository = mock(UserRepository::class.java)

    private val validator = Validation.buildDefaultValidatorFactory().validator

    private val service =
        UserService(
            userRepository = userRepository,
            tokenRepository = mock(TokenRepository::class.java),
            passwordEncoder = mock(PasswordEncoder::class.java),
            userMapper = UserMapperImpl(),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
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
        )

    @Test
    fun `sign-up refuses a nickname with the bots' prefix, in any case, as a field error`() {
        listOf("bot_rookie", "BOT_me", "Bot_x").forEach { nickname ->
            assertThat(validator.validate(signUp(nickname)).map { it.propertyPath.toString() to it.message })
                .describedAs(nickname)
                .contains("nickname" to "reserved")
        }
    }

    @Test
    fun `sign-up refuses the bots' prefix in the service too, before anything is saved`() {
        val ex = assertThrows(ApiException::class.java) { service.create(signUp("Bot_Rookie")) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        verify(userRepository, never()).save(nn(any(User::class.java)))
    }

    @Test
    fun `a nickname merely containing bot is fine`() {
        listOf("robot_x", "botany", "bot", "abbot_1").forEach { nickname ->
            assertThat(validator.validate(signUp(nickname)).filter { it.propertyPath.toString() == "nickname" }).describedAs(nickname).isEmpty()
        }
    }

    @Test
    fun `a rename to the bots' prefix is refused, at the edge and in the service`() {
        assertThat(validator.validate(UserUpdateDto(nickname = "bot_anna")).map { it.message }).contains("reserved")

        val ex = assertThrows(ApiException::class.java) { service.update(signedIn(user), UserUpdateDto(nickname = "Bot_Anna")) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        verify(userRepository, never()).save(nn(any(User::class.java)))
    }

    @Test
    fun `somebody who already holds such a name keeps it`() {
        val legacy = User(id = 7L, email = "old@example.com", nickname = "bot_fan", roles = listOf(UserRole.USER), enabled = true)

        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        service.update(signedIn(legacy), UserUpdateDto(nickname = "bot_fan", bio = "since 2025"))

        val captor = ArgumentCaptor.forClass(User::class.java)
        verify(userRepository).save(nn(captor.capture()))
        assertThat(captor.value.nickname).isEqualTo("bot_fan")
    }

    @Test
    fun `a derived nickname with the bots' prefix falls back to the placeholder`() {
        assertThat(service.availableNickname("bot_alex").lowercase()).doesNotStartWith("bot_")
        assertThat(service.availableNickname("BOT_alex").lowercase()).doesNotStartWith("bot_")
        assertThat(service.availableNickname("alex")).isEqualTo("alex")
    }

    private fun signUp(nickname: String) = UserCreateDto(email = "a@example.com", nickname = nickname, password = "Str0ng!Passw0rd")

    private fun signedIn(who: User): Authentication {
        val principal = UserPrincipal(who)

        return UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
