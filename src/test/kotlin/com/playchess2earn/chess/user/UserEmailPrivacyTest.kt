package com.playchess2earn.chess.user

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import java.math.BigDecimal
import java.util.Date
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.crypto.password.PasswordEncoder

/**
 * Whose address a payload is allowed to carry.
 *
 * `UserDto` is what a stranger gets for a public profile AND what a lobby row
 * nests for both players -- and `GET /lobby` is `permitAll`, so an anonymous
 * request for the open boards was answering with the players' e-mail addresses.
 * The address is now added back by the `/user/@me` paths alone.
 */
class UserEmailPrivacyTest {
    private val mapper = UserMapperImpl()

    private fun user(nickname: String) =
        User(
            id = nickname.hashCode().toLong(),
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    @Test
    fun theRestProjectionOfAUserCarriesNoAddress() {
        assertThat(mapper.mapToDto(user("winged004")).email).isNull()
    }

    @Test
    fun andTheAbsenceSurvivesSerialisation() {
        val json = ObjectMapper().writeValueAsString(mapper.mapToDto(user("winged004")))

        // NON_NULL is what turns the null into a missing key rather than
        // `"email": null`, which still tells a reader the field is there.
        assertThat(json).doesNotContain("\"email\"").doesNotContain("winged004@example.com")
    }

    @Test
    fun aLobbyRowNamesItsPlayersWithoutAddressingThem() {
        val registry = mock(SimpUserRegistry::class.java)

        given(registry.getUser(anyString())).willReturn(null)

        val lobbyMapper = LobbyMapperImpl(mapper)

        // The registry is @Autowired into the abstract parent; a hand-built
        // mapper has to be given one or the presence @AfterMapping NPEs.
        com.playchess2earn.chess.lobby.LobbyMapper::class.java
            .getDeclaredField("registry")
            .apply { isAccessible = true }
            .set(lobbyMapper, registry)

        val white = user("kingslayer_x")
        val black = user("angryswan732")

        val row =
            lobbyMapper.mapToDto(
                LobbyGame(
                    id = "board1",
                    bet = BigDecimal.TEN,
                    timeLimit = GameTimeLimit.LIMITED,
                    variant = GameVariant.CLASSIC,
                    recordable = false,
                    side = GameSideSelection.RANDOM,
                    whitePlayer = white,
                    blackPlayer = black,
                    creatorNickname = white.nickname,
                    type = GameType.PUBLIC,
                    creator = white,
                ).apply { createdAt = Date(1_787_000_000_000) },
            )

        assertThat(row.creator.email).isNull()
        assertThat(row.whitePlayer?.email).isNull()
        assertThat(row.blackPlayer?.email).isNull()

        // The row still names them -- this is a public board list, not a redaction.
        assertThat(row.whitePlayer?.nickname).isEqualTo("kingslayer_x")
        assertThat(row.blackPlayer?.nickname).isEqualTo("angryswan732")

        val json = ObjectMapper().writeValueAsString(row)

        assertThat(json).doesNotContain("@example.com")
    }

    @Test
    fun butYourOwnRecordStillCarriesYours() {
        val me = user("winged004")

        val stats = mock(UserGameStatsProvider::class.java)

        given(stats.statsFor(anyLong())).willReturn(UserGameStats.EMPTY)

        val service =
            UserService(
                userRepository = mock(UserRepository::class.java),
                tokenRepository = mock(TokenRepository::class.java),
                passwordEncoder = mock(PasswordEncoder::class.java),
                // The real one, because the point is that it leaves the address
                // out and the service is what puts it back.
                userMapper = mapper,
                eventPublisher = mock(ApplicationEventPublisher::class.java),
                fileService = mock(FileService::class.java),
                jwtProvider = mock(JwtProvider::class.java),
                userGameStatsProvider = stats,
                userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java),
                sessionService = mock(SessionService::class.java),
                accountLockProvider = mock(AccountLockProvider::class.java),
                chatMuteProvider = mock(ChatMuteProvider::class.java),
                responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
                onlinePresenceService = mock(OnlinePresenceService::class.java),
                userOnlineVisibilityProvider = mock(UserOnlineVisibilityProvider::class.java),
                userFriendshipProvider = mock(UserFriendshipProvider::class.java),
            )

        val authentication =
            UsernamePasswordAuthenticationToken(UserPrincipal(me), null, emptyList())

        assertThat(service.getCurrentUser(authentication).email)
            .isEqualTo("winged004@example.com")
    }
}
