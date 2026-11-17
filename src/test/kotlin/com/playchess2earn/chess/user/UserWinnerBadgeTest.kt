package com.playchess2earn.chess.user

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.UserDto
import com.playchess2earn.chess.user.dto.UserWinnerBadgeDto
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
 * The winner badges a sponsored event's prize winner carries on their public
 * profile (EG-763).
 *
 * Additive and nullable, like the sponsor card's key (EG-756): a player with
 * no badge has no `winnerBadges` key at all, and an old client ignores it.
 */
class UserWinnerBadgeTest {
    private val userRepository = mock(UserRepository::class.java)
    private val userMapper = mock(UserMapper::class.java)
    private val userGameStatsProvider = mock(UserGameStatsProvider::class.java)
    private val onlineVisibility = mock(UserOnlineVisibilityProvider::class.java)
    private val badges = mutableMapOf<Long, List<UserWinnerBadgeDto>>()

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
            userSponsorProvider = UserSponsorProvider { null },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { badges[it].orEmpty() },
        )

    @BeforeEach
    fun setUp() {
        val user =
            User(
                id = 7L,
                email = "champion@example.com",
                nickname = "dr_caro_kann",
                roles = listOf(UserRole.USER),
            )

        given(onlineVisibility.onlineVisibilityFor(anyLong())).willReturn(AudiencePolicy.FRIENDS)
        given(userRepository.findByNickname("dr_caro_kann")).willReturn(user)
        given(userMapper.mapToDto(nn(any(User::class.java))))
            .willReturn(UserDto(id = 7L, nickname = "dr_caro_kann", roles = emptyList()))
        given(userGameStatsProvider.statsFor(7L)).willReturn(UserGameStats(0L, 0, 0))
    }

    private fun badge(
        place: Int,
        logoUrl: String? = "https://cdn.example.com/nordwing.png",
    ) = UserWinnerBadgeDto(
        sponsorId = 3L,
        sponsorSlug = "nordwing",
        sponsorName = "NORDWING",
        logoUrl = logoUrl,
        accent = "#c9d645",
        place = place,
        wonAt = 1_790_000_000_000L,
    )

    @Test
    fun `a sponsored event's prize winner's public profile must carry their winner badges`() {
        badges[7L] = listOf(badge(place = 1), badge(place = 2))

        val dto = service.getUser("dr_caro_kann", viewerId = 99L)

        assertThat(dto.winnerBadges).isEqualTo(badges[7L])
    }

    @Test
    fun `the badges must reach the wire under a winnerBadges key, with the brand, the place and when it was won`() {
        badges[7L] = listOf(badge(place = 1, logoUrl = null))

        val json = ObjectMapper().readTree(ObjectMapper().writeValueAsString(service.getUser("dr_caro_kann")))
        val badge = json["winnerBadges"].single()

        assertThat(json["winnerBadges"].size()).isEqualTo(1)
        assertThat(badge["sponsorId"].asLong()).isEqualTo(3L)
        assertThat(badge["sponsorSlug"].asText()).isEqualTo("nordwing")
        assertThat(badge["sponsorName"].asText()).isEqualTo("NORDWING")
        assertThat(badge["accent"].asText()).isEqualTo("#c9d645")
        assertThat(badge["place"].asInt()).isEqualTo(1)
        assertThat(badge["wonAt"].asLong()).isEqualTo(1_790_000_000_000L)
        assertThat(badge.has("logoUrl")).isFalse()
    }

    @Test
    fun `a player with no winner badge must carry no winnerBadges key at all`() {
        val dto = service.getUser("dr_caro_kann", viewerId = 99L)
        val json = ObjectMapper().readTree(ObjectMapper().writeValueAsString(dto))

        assertThat(dto.winnerBadges).isNull()
        assertThat(json.has("winnerBadges")).isFalse()
    }
}
