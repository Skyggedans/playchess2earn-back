package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.lobby.dto.LobbyCommissionDto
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
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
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
import java.util.Optional

/**
 * What a lobby mutator decides from: the row as read under its lock
 * ([LobbyRowLock.findByIdForUpdate]), never an earlier read (EG-507).
 *
 * Each case gives the plain read the waiting board a racing request would have
 * seen, and the locked read what had been committed by the time the lock was
 * granted. The decision must follow the locked read, before any money moves.
 * The race itself, on Postgres, is `LobbyAcceptRaceTest`.
 */
class LobbyServiceRowLockTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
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
            userRepository = mock(UserRepository::class.java),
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

    private val creator = User(id = 7L, email = "creator@example.com", nickname = "creator", roles = listOf(UserRole.USER))
    private val acceptor = User(id = 8L, email = "acceptor@example.com", nickname = "acceptor", roles = listOf(UserRole.USER))

    private fun board(
        status: LobbyGameStatus,
        type: GameType = GameType.PUBLIC,
    ) = LobbyGame(
        id = "g1",
        bet = BigDecimal.TEN,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.WHITE,
        whitePlayer = creator,
        blackPlayer = if (status == LobbyGameStatus.ACCEPTED) acceptor else null,
        status = status,
        creatorNickname = creator.nickname,
        acceptedNickname = if (status == LobbyGameStatus.ACCEPTED) acceptor.nickname else null,
        type = type,
        nicknameToChallenge = if (type == GameType.CHALLENGE) acceptor.nickname else null,
        creator = creator,
    )

    /** Waiting when read, taken by the time the lock was granted. */
    private fun givenTakenMeanwhile(type: GameType = GameType.PUBLIC) {
        given(lobbyRepository.findById("g1")).willReturn(Optional.of(board(LobbyGameStatus.WAIT, type)))
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(board(LobbyGameStatus.ACCEPTED, type))
    }

    private fun assertRefused(
        message: String,
        block: () -> Unit,
    ) {
        assertThatThrownBy { block() }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining(message)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)

        verifyNoInteractions(moneyService)
        verify(lobbyRepository, never()).saveAndFlush(anyLobbyGame())
    }

    @Test
    fun `an accept that finds the board taken under the lock moves no money`() {
        givenTakenMeanwhile()

        assertRefused("Lobby game is accepted") { service.acceptGame(acceptor, "g1") }
    }

    @Test
    fun `a cancel that finds the board taken under the lock refunds nothing`() {
        givenTakenMeanwhile()

        assertRefused("Lobby is accepted") { service.cancelGame(creator, "g1") }
    }

    @Test
    fun `a boost that finds the board taken under the lock reserves nothing`() {
        givenTakenMeanwhile()

        assertRefused("Lobby game not found in the waiting list") {
            service.setGameCommission(creator, LobbyCommissionDto(id = "g1", commission = BigDecimal.ONE))
        }
    }

    @Test
    fun `cancelling every challenge leaves the one taken under the lock alone`() {
        given(lobbyRepository.findByCreatorNicknameAndTypeAndStatus(creator.nickname, GameType.CHALLENGE, LobbyGameStatus.WAIT))
            .willReturn(listOf(board(LobbyGameStatus.WAIT, GameType.CHALLENGE)))
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(board(LobbyGameStatus.ACCEPTED, GameType.CHALLENGE))

        service.cancelAllChallenges(creator)

        verifyNoInteractions(moneyService)
        verify(lobbyRepository, never()).saveAndFlush(anyLobbyGame())
        verifyNoInteractions(eventPublisher)
    }

    @Test
    fun `cancelling every challenge still cancels the ones waiting under the lock`() {
        given(lobbyRepository.findByCreatorNicknameAndTypeAndStatus(creator.nickname, GameType.CHALLENGE, LobbyGameStatus.WAIT))
            .willReturn(listOf(board(LobbyGameStatus.WAIT, GameType.CHALLENGE)))
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(board(LobbyGameStatus.WAIT, GameType.CHALLENGE))
        given(lobbyRepository.saveAndFlush(anyLobbyGame())).willAnswer { it.arguments[0] }

        service.cancelAllChallenges(creator)

        val saved = ArgumentCaptor.forClass(LobbyGame::class.java)

        verify(moneyService).cancelReserve("g1")
        verify(lobbyRepository).saveAndFlush(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(LobbyGameStatus.CANCELED)
    }

    private fun anyLobbyGame(): LobbyGame = nn(any(LobbyGame::class.java))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
