package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.UserDto
import java.util.Date
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.crypto.password.PasswordEncoder

/**
 * The chat mute rides on `GET /user/@me` only, on exactly the terms the account
 * lock does.
 *
 * The client needs it to explain a disabled composer; nobody else's client needs
 * to know that a player has been muted at all, which is a privacy guarantee and
 * so is enforced here, at the data layer, rather than in the UI.
 */
class UserServiceMuteTest {
    private val userRepository = mock(UserRepository::class.java)
    private val userMapper = mock(UserMapper::class.java)
    private val chatMuteProvider = mock(ChatMuteProvider::class.java)
    private val userGameStatsProvider = mock(UserGameStatsProvider::class.java)
    private val userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java)

    private val onlineVisibility = mock(UserOnlineVisibilityProvider::class.java)

    private val service =
        UserService(
            userRepository = userRepository,
            tokenRepository = mock(TokenRepository::class.java),
            passwordEncoder = mock(PasswordEncoder::class.java),
            userMapper = userMapper,
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            fileService = mock(FileService::class.java),
            jwtProvider = mock(JwtProvider::class.java),
            userGameStatsProvider = userGameStatsProvider,
            userChallengePolicyProvider = userChallengePolicyProvider,
            sessionService = mock(SessionService::class.java),
            accountLockProvider = mock(AccountLockProvider::class.java),
            chatMuteProvider = chatMuteProvider,
            responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
            onlinePresenceService = mock(OnlinePresenceService::class.java),
            userOnlineVisibilityProvider = onlineVisibility,
            userFriendshipProvider = mock(UserFriendshipProvider::class.java),
            userSeatProvider = UserSeatProvider { false },
            userSponsorProvider = UserSponsorProvider { null },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val mutedAt = Date(1_700_000_000_000)
    private val mutedUntil = Date(1_700_604_800_000)

    private fun mutedUser() = User(id = 7L, email = "a@example.com", nickname = "winged004", roles = listOf(UserRole.USER))

    private fun dto() = UserDto(id = 7L, email = "a@example.com", nickname = "winged004", roles = listOf(UserRole.USER))

    private fun standingMute() =
        ChatMuteSnapshot(
            reason = "Chat abuse confirmed by Tribunal",
            caseId = 1531L,
            mutedAt = mutedAt,
            mutedUntil = mutedUntil,
        )

    private fun authenticationFor(user: User) =
        mock(org.springframework.security.core.Authentication::class.java).also {
            given(it.isAuthenticated).willReturn(true)
            given(it.principal).willReturn(UserPrincipal(user))
        }

    private fun givenStats() {
        given(userGameStatsProvider.statsFor(7L)).willReturn(UserGameStats.EMPTY)
    }

    @BeforeEach
    fun stubOnlineVisibility() {
        // Unstubbed, a Mockito mock answers null where Kotlin promises an enum,
        // and the presence overlay NPEs. FRIENDS is the real default, and keeps
        // presence off these payloads — none of these tests is about it.
        given(onlineVisibility.onlineVisibilityFor(anyLong())).willReturn(AudiencePolicy.FRIENDS)
    }

    @Test
    fun `getCurrentUser carries the caller's own standing mute`() {
        val user = mutedUser()

        givenStats()
        given(userMapper.mapToDto(nn(user))).willReturn(dto())
        given(chatMuteProvider.muteFor(7L)).willReturn(standingMute())

        val result = service.getCurrentUser(authenticationFor(user))

        assertThat(result.mute).isNotNull
        assertThat(result.mute?.reason).isEqualTo("Chat abuse confirmed by Tribunal")
        assertThat(result.mute?.caseId).isEqualTo(1531L)
        assertThat(result.mute?.mutedAt).isEqualTo(mutedAt.time)
        // The term is what the composer's note counts down to.
        assertThat(result.mute?.mutedUntil).isEqualTo(mutedUntil.time)
    }

    @Test
    fun `getCurrentUser leaves mute null for somebody who is not muted`() {
        val user = mutedUser()

        givenStats()
        given(userMapper.mapToDto(nn(user))).willReturn(dto())
        given(chatMuteProvider.muteFor(7L)).willReturn(null)

        assertThat(service.getCurrentUser(authenticationFor(user)).mute).isNull()
    }

    /**
     * THE visitor guarantee: a mute is a sanction against a person, and reading
     * their profile must not disclose it.
     */
    @Test
    fun `getUser never carries a mute, even for a muted player`() {
        val user = mutedUser()

        givenStats()
        given(userRepository.findByNickname("winged004")).willReturn(user)
        given(userMapper.mapToDto(nn(user))).willReturn(dto())
        given(userChallengePolicyProvider.challengePolicyFor(7L)).willReturn(AudiencePolicy.EVERYONE)
        given(chatMuteProvider.muteFor(7L)).willReturn(standingMute())

        assertThat(service.getUser("winged004").mute).isNull()
    }
}
