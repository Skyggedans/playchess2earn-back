package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.reputation.ReputationBand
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
 * The band the profile chip is coloured by.
 *
 * The payload never carried one, so the client derived it from the score with
 * its own copy of the ladder — while the Reputation tab on the same page read
 * the server's band off `ReputationDto`. Two answers to one question, and the
 * day somebody moves a threshold they disagree.
 *
 * `ReputationBand` lives in `shared`, so saying it here costs `user` no
 * dependency on `reputation` at all.
 */
class UserReputationBandTest {
    private val userRepository = mock(UserRepository::class.java)
    private val userMapper = mock(UserMapper::class.java)
    private val gameStats = mock(UserGameStatsProvider::class.java)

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
            userGameStatsProvider = gameStats,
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

    private fun bandFor(score: Int): ReputationBand? {
        val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

        given(userRepository.findByNickname("u")).willReturn(user)
        given(userMapper.mapToDto(nn(any(User::class.java))))
            .willReturn(UserDto(id = 1L, nickname = "u", roles = emptyList(), reputation = score))
        given(gameStats.statsFor(1L)).willReturn(UserGameStats.EMPTY)

        return service.getUser("u").reputationBand
    }

    @BeforeEach
    fun stubOnlineVisibility() {
        // Unstubbed, a Mockito mock answers null where Kotlin promises an enum,
        // and the presence overlay NPEs. FRIENDS is the real default, and keeps
        // presence off these payloads — none of these tests is about it.
        given(onlineVisibility.onlineVisibilityFor(anyLong())).willReturn(AudiencePolicy.FRIENDS)
    }

    @Test
    fun `a public profile carries the band, not just the number`() {
        assertThat(bandFor(80)).isEqualTo(ReputationBand.GOOD)
    }

    @Test
    fun `every rung of the ladder is reachable, and inclusive of its floor`() {
        assertThat(bandFor(90)).isEqualTo(ReputationBand.EXCELLENT)
        assertThat(bandFor(89)).isEqualTo(ReputationBand.GOOD)
        assertThat(bandFor(70)).isEqualTo(ReputationBand.GOOD)
        assertThat(bandFor(69)).isEqualTo(ReputationBand.WARNING)
        assertThat(bandFor(50)).isEqualTo(ReputationBand.WARNING)
        assertThat(bandFor(49)).isEqualTo(ReputationBand.RESTRICTED)
        assertThat(bandFor(30)).isEqualTo(ReputationBand.RESTRICTED)
        assertThat(bandFor(29)).isEqualTo(ReputationBand.SUSPENDED)
        assertThat(bandFor(0)).isEqualTo(ReputationBand.SUSPENDED)
    }

    @Test
    fun `it is the same enum the rest of the platform gates on`() {
        // Not a second ladder written down beside the first: the profile and the
        // stake caps, the withdrawal speed and tournament access all read this
        // one, so a threshold can only ever move in one place.
        assertThat(bandFor(64)).isEqualTo(ReputationBand.of(64))
    }
}
