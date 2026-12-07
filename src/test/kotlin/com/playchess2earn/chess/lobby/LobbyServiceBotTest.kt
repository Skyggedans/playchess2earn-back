package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.LobbyGameReadyToStartEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.math.BigDecimal

/**
 * A bot game (EG-882) is a lobby game for the reason an arena pairing is one:
 * everything that has to happen when two players sit down hangs off the ready
 * event. It is free, unrated, unrecorded and private — a challenge born
 * accepted, so it never reaches the board — and nothing is escrowed for it.
 * The bots are played from the bot page only: a challenge naming one, or a
 * bot posting a board of its own, is refused.
 */
class LobbyServiceBotTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val service =
        LobbyService(
            lobbyRepository = lobbyRepository,
            lobbyMapper = mock(LobbyMapper::class.java),
            moneyService = moneyService,
            eventPublisher = eventPublisher,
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

    private val zoe = User(id = 3L, email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER))
    private val knight =
        User(id = 9L, email = "bot_knight@bots.invalid", nickname = "bot_knight", roles = listOf(UserRole.USER, UserRole.BOT))

    @Test
    fun `a bot pairing is a free unrated private game born accepted, with both seats filled and nothing escrowed`() {
        given(lobbyRepository.saveAndFlush(nn(any(LobbyGame::class.java)))).willAnswer { it.getArgument<LobbyGame>(0) }

        val lobby =
            service.createBotPairing(
                white = knight,
                black = zoe,
                creator = zoe,
                variant = GameVariant.ANTICHESS,
                timeLimit = GameTimeLimit.LIMITED,
                timeMs = 300_000,
                timeIncrementMs = 3_000,
            )

        assertThat(lobby.bet).isEqualByComparingTo(BigDecimal.ZERO)
        assertThat(lobby.isRated).isFalse()
        assertThat(lobby.type).isEqualTo(GameType.CHALLENGE)
        assertThat(lobby.status).isEqualTo(LobbyGameStatus.ACCEPTED)
        assertThat(lobby.recordable).isFalse()
        assertThat(lobby.whitePlayer).isEqualTo(knight)
        assertThat(lobby.blackPlayer).isEqualTo(zoe)
        assertThat(lobby.creator).isEqualTo(zoe)
        assertThat(lobby.side).isEqualTo(GameSideSelection.BLACK)
        assertThat(lobby.nicknameToChallenge).isEqualTo("bot_knight")
        assertThat(lobby.variant).isEqualTo(GameVariant.ANTICHESS)
        assertThat(lobby.time).isEqualTo(300_000)
        assertThat(lobby.timeIncrement).isEqualTo(3_000)
        verify(eventPublisher).publishEvent(LobbyGameReadyToStartEvent(lobby.id))
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `a player cannot challenge a bot from the lobby`() {
        given(userRepository.findByNickname("bot_knight")).willReturn(knight)

        assertThatThrownBy { service.createGame(zoe, challenge("bot_knight")) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)

        verify(lobbyRepository, never()).saveAndFlush(nn(any(LobbyGame::class.java)))
    }

    @Test
    fun `a bot cannot post a board of its own`() {
        assertThatThrownBy { service.createGame(knight, challenge(nickname = null, type = GameType.PUBLIC)) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)

        verify(lobbyRepository, never()).saveAndFlush(nn(any(LobbyGame::class.java)))
    }

    private fun challenge(
        nickname: String?,
        type: GameType = GameType.CHALLENGE,
    ) = LobbyGameCreateDto(
        bet = BigDecimal.ZERO,
        time = 180_000,
        timeIncrement = 2_000,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.WHITE,
        type = type,
        nicknameToChallenge = nickname,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
