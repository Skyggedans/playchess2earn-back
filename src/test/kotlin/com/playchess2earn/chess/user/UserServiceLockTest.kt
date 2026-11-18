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
import org.springframework.security.core.Authentication
import org.springframework.security.crypto.password.PasswordEncoder


/**
 * The account lock rides on `GET /user/@me` only. The visitor guarantee — that a
 * locked player's public profile renders like anyone else's — is enforced here,
 * at the data layer, not in the UI.
 */
class UserServiceLockTest {

    private val userRepository = mock(UserRepository::class.java)
    private val onlineVisibility = mock(UserOnlineVisibilityProvider::class.java)
    private val userMapper = mock(UserMapper::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)
    private val userGameStatsProvider = mock(UserGameStatsProvider::class.java)
    private val userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java)

    private val service = UserService(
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
        accountLockProvider = accountLockProvider,
        chatMuteProvider = mock(ChatMuteProvider::class.java),
        responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
        onlinePresenceService = mock(OnlinePresenceService::class.java),
        userOnlineVisibilityProvider = onlineVisibility,
        userFriendshipProvider = mock(UserFriendshipProvider::class.java),
        userSeatProvider = UserSeatProvider { false },
        userSponsorProvider = UserSponsorProvider { null },
        userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
    )

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val lockedAt = Date(1_700_000_000_000)

    private fun lockedUser() =
        User(id = 7L, email = "a@example.com", nickname = "winged004", roles = listOf(UserRole.USER))

    private fun dto() = UserDto(id = 7L, email = "a@example.com", nickname = "winged004", roles = listOf(UserRole.USER))

    private fun standingLock() = AccountLockSnapshot(
        reason = "Engine assistance confirmed by Tribunal",
        caseId = 1531L,
        lockedAt = lockedAt,
        lockedUntil = null,
        kind = AccountLockKind.FREEZE,
    )

    private fun authenticationFor(user: User): Authentication {
        val authentication = mock(Authentication::class.java)

        given(authentication.isAuthenticated).willReturn(true)
        given(authentication.principal).willReturn(UserPrincipal(user))

        return authentication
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
    fun `getCurrentUser carries the callers own standing lock`() {
        val user = lockedUser()

        givenStats()
        given(userMapper.mapToDto(nn(user))).willReturn(dto())
        given(accountLockProvider.lockFor(7L)).willReturn(standingLock())

        val result = service.getCurrentUser(authenticationFor(user))

        assertThat(result.lock).isNotNull
        assertThat(result.lock?.reason).isEqualTo("Engine assistance confirmed by Tribunal")
        assertThat(result.lock?.caseId).isEqualTo(1531L)
        assertThat(result.lock?.lockedAt).isEqualTo(lockedAt.time)
        // Null term = permanent; the one semantic that must survive the mapping.
        assertThat(result.lock?.lockedUntil).isNull()
        // What the lockout screen branches on: history and withdrawal, or not.
        assertThat(result.lock?.kind).isEqualTo(AccountLockKind.FREEZE)
    }

    @Test
    fun `getCurrentUser leaves lock null for an unlocked caller`() {
        val user = lockedUser()

        givenStats()
        given(userMapper.mapToDto(nn(user))).willReturn(dto())
        given(accountLockProvider.lockFor(7L)).willReturn(null)

        assertThat(service.getCurrentUser(authenticationFor(user)).lock).isNull()
    }

    /**
     * THE visitor guarantee: someone else reading a locked player's profile must
     * never receive the lock. If this regresses, every visitor's client could
     * render a lockout for a player who is not them.
     */
    @Test
    fun `getUser never carries a lock, even for a locked player`() {
        val user = lockedUser()

        givenStats()
        given(userRepository.findByNickname("winged004")).willReturn(user)
        given(userMapper.mapToDto(nn(user))).willReturn(dto())
        given(userChallengePolicyProvider.challengePolicyFor(7L)).willReturn(AudiencePolicy.EVERYONE)
        given(accountLockProvider.lockFor(7L)).willReturn(standingLock())

        assertThat(service.getUser("winged004").lock).isNull()
    }
}
