package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.math.BigDecimal

/**
 * A service account — the deploy canary's player — plays only the other
 * service account, for nothing, by private challenge. Not a rule about
 * trust: their games are hidden from every public list, and a hidden game
 * against a real player would be a game that player cannot find again.
 */
class LobbyServiceServiceAccountTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val service =
        LobbyService(
            lobbyRepository = lobbyRepository,
            lobbyMapper = mock(LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            objectMapper = mock(ObjectMapper::class.java),
            redisTemplate = redisTemplate,
            userService = mock(UserService::class.java),
            userRepository = userRepository,
            accountLockProvider = mock(AccountLockProvider::class.java),
            recordingPolicy = RecordingPolicy(RecordingProperties(), AntiCheatProperties()),
            geoGuard = mock(GeoGuard::class.java),
            responsibleGuard = mock(ResponsibleGuard::class.java),
            limits = LobbyLimitsProperties(),
            antiCheat = AntiCheatProperties(),
            seatCapture = mock(SeatCaptureService::class.java),
            fullSeats = mock(FullSeatGuard::class.java),
            self = mock(LobbyService::class.java),
        )

    private val canaryWhite =
        User(id = 1L, email = "canary-white@pc2e.local", nickname = "canary-white", roles = listOf(UserRole.USER, UserRole.SERVICE))
    private val canaryBlack =
        User(id = 2L, email = "canary-black@pc2e.local", nickname = "canary-black", roles = listOf(UserRole.USER, UserRole.SERVICE))
    private val player = User(id = 3L, email = "p@example.com", nickname = "winged004", roles = listOf(UserRole.USER))

    private fun challenge(
        nickname: String?,
        bet: BigDecimal = BigDecimal.ZERO,
        type: GameType = GameType.CHALLENGE,
    ) = LobbyGameCreateDto(
        bet = bet,
        time = 180_000,
        timeIncrement = 2_000,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.WHITE,
        type = type,
        nicknameToChallenge = nickname,
    )

    private fun waiting(
        creator: User,
        challenged: String?,
        type: GameType = GameType.CHALLENGE,
    ) = LobbyGame(
        id = "g1",
        bet = BigDecimal.ZERO,
        timeLimit = GameTimeLimit.LIMITED,
        time = 180_000,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.WHITE,
        creatorNickname = creator.nickname,
        nicknameToChallenge = challenged,
        type = type,
        creator = creator,
        whitePlayer = creator,
    )

    private fun assertRefused(block: () -> Unit) {
        assertThatThrownBy { block() }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Service accounts play only each other")
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)

        verify(lobbyRepository, never()).saveAndFlush(org.mockito.ArgumentMatchers.any(LobbyGame::class.java))
    }

    @Test
    fun `a service account cannot post a public game`() {
        assertRefused { service.createGame(canaryWhite, challenge(nickname = null, type = GameType.PUBLIC)) }
    }

    @Test
    fun `a service account cannot challenge a player`() {
        given(userRepository.findByNickname("winged004")).willReturn(player)

        assertRefused { service.createGame(canaryWhite, challenge("winged004")) }
    }

    @Test
    fun `a service account cannot stake anything, even against the other one`() {
        given(userRepository.findByNickname("canary-black")).willReturn(canaryBlack)

        assertRefused { service.createGame(canaryWhite, challenge("canary-black", bet = BigDecimal.ONE)) }
    }

    @Test
    @GameRule("GR-PRES-08")
    fun `a player cannot accept a service account's game`() {
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(waiting(canaryWhite, challenged = "winged004"))

        assertRefused { service.acceptGame(player, "g1") }
    }

    @Test
    fun `a service account cannot accept a player's game`() {
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(waiting(player, challenged = "canary-black"))

        assertRefused { service.acceptGame(canaryBlack, "g1") }
    }
}
