package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.UserUpdateDto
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
 * A nickname stays put while its owner holds a seat (EG-696).
 *
 * A board names its players by the nickname each had when they sat down, and
 * every check of who may move, resign, chat or boost compares against it. A
 * rename at the board left the seat with the old name: the owner could no
 * longer play their own game, and whoever registered the freed name next
 * could, while the stake and the payout stayed on the owner's account.
 */
class UserNicknameChangeTest {
    private val user = User(id = 7L, email = "p@example.com", nickname = "anna", roles = listOf(UserRole.USER), enabled = true)

    private val userRepository = mock(UserRepository::class.java)

    private var seated = false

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
            userSeatProvider = UserSeatProvider { it == 7L && seated },
            userSponsorProvider = UserSponsorProvider { null },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
        )

    @Test
    fun `away from any board the nickname changes`() {
        assertThat(saved(UserUpdateDto(nickname = "bella")).nickname).isEqualTo("bella")
    }

    @Test
    fun `at a board a new nickname is refused with a 409, and nothing is saved`() {
        seated = true

        val ex = assertThrows(ApiException::class.java) { service.update(signedIn(), UserUpdateDto(nickname = "bella")) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.CONFLICT)
        verify(userRepository, never()).save(nn(any(User::class.java)))
    }

    @Test
    fun `at a board the rest of the profile still saves under the same nickname`() {
        seated = true

        val saved = saved(UserUpdateDto(nickname = "anna", bio = "e4 forever"))

        assertThat(saved.nickname).isEqualTo("anna")
        assertThat(saved.bio).isEqualTo("e4 forever")
    }

    /** It used to be `nickname!!`: a profile save that left the field out was a 500. */
    @Test
    fun `a profile saved without a nickname keeps the one it has`() {
        assertThat(saved(UserUpdateDto(bio = "e4 forever")).nickname).isEqualTo("anna")
    }

    /** What [UserService.update] hands the repository for [dto]. */
    private fun saved(dto: UserUpdateDto): User {
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.arguments[0] }

        service.update(signedIn(), dto)

        val captor = ArgumentCaptor.forClass(User::class.java)

        verify(userRepository).save(nn(captor.capture()))

        return captor.value
    }

    private fun signedIn(): Authentication {
        val principal = UserPrincipal(user)

        return UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
    }

    // Launders a Mockito matcher (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
