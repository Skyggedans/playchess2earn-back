package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.UserDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher

/**
 * The badge on a public profile.
 *
 * A verified playing title when the account carries one, and otherwise the tier
 * the headline rating earns — the same way `PlayerDto.title` already resolves it
 * for the leaderboard. Two surfaces showing different badges for one player is
 * the bug worth catching, so both go through `playerTitleLabel`.
 */
class UserServiceTitleTest {
    private val userRepository = mock(UserRepository::class.java)
    private val userMapper = mock(UserMapper::class.java)
    private val userGameStatsProvider = mock(UserGameStatsProvider::class.java)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val onlineVisibility = mock(UserOnlineVisibilityProvider::class.java)

    private val service =
        UserService(
            userRepository = userRepository,
            tokenRepository = mock(TokenRepository::class.java),
            passwordEncoder = mock(org.springframework.security.crypto.password.PasswordEncoder::class.java),
            userMapper = userMapper,
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            fileService = mock(FileService::class.java),
            jwtProvider = mock(JwtProvider::class.java),
            userGameStatsProvider = userGameStatsProvider,
            userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java),
            sessionService = mock(SessionService::class.java),
            accountLockProvider = mock(AccountLockProvider::class.java),
            chatMuteProvider = mock(ChatMuteProvider::class.java),
            responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
            onlinePresenceService = mock(OnlinePresenceService::class.java),
            userOnlineVisibilityProvider = onlineVisibility,
            userFriendshipProvider = mock(UserFriendshipProvider::class.java),
            userSeatProvider = UserSeatProvider { false },
            userSponsorProvider = UserSponsorProvider { null },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
        )

    private fun titleFor(
        rating: Int,
        storedTitle: String? = null,
    ): String? {
        val user =
            User(
                id = 1L,
                email = "u@example.com",
                nickname = "u",
                roles = listOf(UserRole.USER),
                rating = rating,
                title = storedTitle,
            )

        given(userRepository.findByNickname("u")).willReturn(user)
        given(userMapper.mapToDto(nn(any(User::class.java))))
            .willReturn(
                UserDto(
                    id = 1L,
                    email = "u@example.com",
                    nickname = "u",
                    roles = emptyList(),
                    rating = rating,
                    title = storedTitle,
                ),
            )
        given(userGameStatsProvider.statsFor(1L)).willReturn(UserGameStats(0L, 0, 0))

        return service.getUser("u").title
    }

    @BeforeEach
    fun stubOnlineVisibility() {
        // Unstubbed, a Mockito mock answers null where Kotlin promises an enum,
        // and the presence overlay NPEs. FRIENDS is the real default, and keeps
        // presence off these payloads — none of these tests is about it.
        given(onlineVisibility.onlineVisibilityFor(anyLong())).willReturn(AudiencePolicy.FRIENDS)
    }

    @Test
    fun `a grandmaster rating earns the top badge`() {
        assertThat(titleFor(2600)).isEqualTo("GM")
    }

    @Test
    fun `the bands are inclusive of their floor`() {
        assertThat(titleFor(1900)).isEqualTo("CM")
        assertThat(titleFor(1899)).isNull()
    }

    @Test
    fun `an ordinary rating earns no badge at all, rather than an empty one`() {
        // Null, not "": the client renders the badge only when there is one, and
        // an empty string would draw an empty chip.
        assertThat(titleFor(1500)).isNull()
    }

    @Test
    fun `a verified title outranks the tier the rating would have earned`() {
        // V111 reads this off a linked lichess or chess.com account; deriving
        // over it discarded exactly what that column was added to carry.
        assertThat(titleFor(1263, storedTitle = "GM")).isEqualTo("GM")
    }

    @Test
    fun `a blank stored title falls back to the tier rather than showing nothing`() {
        assertThat(titleFor(2600, storedTitle = " ")).isEqualTo("GM")
        assertThat(titleFor(1263, storedTitle = "")).isNull()
    }
}
