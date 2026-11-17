package com.playchess2earn.chess.user

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.UserDto
import com.playchess2earn.chess.user.dto.UserSponsorDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.crypto.password.PasswordEncoder

/**
 * The brand a player acts for, on their public profile (EG-756).
 *
 * A visitor to a sponsor's profile is shown the sponsor card; the profile is
 * the only payload that says whom somebody acts for, so it has to carry the
 * brand. Additive and nullable: an unsponsored player's payload has no
 * `sponsor` key at all, and an old client simply ignores it.
 */
class UserSponsorTest {
    private val userRepository = mock(UserRepository::class.java)
    private val userMapper = mock(UserMapper::class.java)
    private val userGameStatsProvider = mock(UserGameStatsProvider::class.java)
    private val onlineVisibility = mock(UserOnlineVisibilityProvider::class.java)
    private val sponsors = mutableMapOf<Long, UserSponsorDto>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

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
            userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java),
            sessionService = mock(SessionService::class.java),
            accountLockProvider = mock(AccountLockProvider::class.java),
            chatMuteProvider = mock(ChatMuteProvider::class.java),
            responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
            onlinePresenceService = mock(OnlinePresenceService::class.java),
            userOnlineVisibilityProvider = onlineVisibility,
            userFriendshipProvider = mock(UserFriendshipProvider::class.java),
            userSeatProvider = UserSeatProvider { false },
            userSponsorProvider = UserSponsorProvider { sponsors[it] },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
        )

    @BeforeEach
    fun setUp() {
        val user =
            User(
                id = 7L,
                email = "brand@example.com",
                nickname = "winged",
                roles = listOf(UserRole.USER),
            )

        given(onlineVisibility.onlineVisibilityFor(anyLong())).willReturn(AudiencePolicy.FRIENDS)
        given(userRepository.findByNickname("winged")).willReturn(user)
        given(userMapper.mapToDto(nn(any(User::class.java))))
            .willReturn(UserDto(id = 7L, nickname = "winged", roles = emptyList()))
        given(userGameStatsProvider.statsFor(7L)).willReturn(UserGameStats(0L, 0, 0))
    }

    @Test
    fun `a sponsor's public profile must name the brand they act for`() {
        sponsors[7L] =
            UserSponsorDto(
                id = 3L,
                slug = "winged",
                name = "Winged",
                logoUrl = "https://cdn.example.com/winged.png",
                accent = "#c9d645",
                verified = true,
            )

        val sponsor = service.getUser("winged", viewerId = 99L).sponsor

        assertThat(sponsor).isEqualTo(sponsors[7L])
    }

    @Test
    fun `the brand must reach the wire under a sponsor key, with its page slug and verified mark`() {
        sponsors[7L] =
            UserSponsorDto(
                id = 3L,
                slug = "winged",
                name = "Winged",
                logoUrl = null,
                accent = null,
                verified = false,
            )

        val json = ObjectMapper().readTree(ObjectMapper().writeValueAsString(service.getUser("winged")))
        val sponsor = json["sponsor"]

        assertThat(sponsor["id"].asLong()).isEqualTo(3L)
        assertThat(sponsor["slug"].asText()).isEqualTo("winged")
        assertThat(sponsor["name"].asText()).isEqualTo("Winged")
        assertThat(sponsor["verified"].asBoolean()).isFalse()
        assertThat(sponsor.has("logoUrl")).isFalse()
    }

    @Test
    fun `an unsponsored player's profile must carry no sponsor key at all`() {
        val dto = service.getUser("winged", viewerId = 99L)
        val json = ObjectMapper().readTree(ObjectMapper().writeValueAsString(dto))

        assertThat(dto.sponsor).isNull()
        assertThat(json.has("sponsor")).isFalse()
    }
}
