package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willDoNothing
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.HashOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.util.Date

/**
 * What a Full create, accept or matchmaking pairing writes about its seats,
 * and when it asks the one-Full-seat rule (GR-PRES-17, GR-PRES-18, EG-639).
 *
 * Each seat at a Full board stores its player's declaration — the consent
 * record a dispute points to — in the transaction that seats them, before any
 * stake moves. A player who already holds a Full seat is refused another
 * before the board is locked and before any money moves: asked once before
 * any lock, then again under their own claim. Off tables never ask.
 *
 * The race itself, on Postgres, is `LobbyFullTableRaceTest`.
 */
@Suppress("UNCHECKED_CAST")
class LobbyServiceCaptureTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val seatCapture = mock(SeatCaptureService::class.java)
    private val fullSeats = mock(FullSeatGuard::class.java)
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>
    private val hashOps = mock(HashOperations::class.java) as HashOperations<String, Any, Any>

    private val service =
        LobbyService(
            lobbyRepository = lobbyRepository,
            lobbyMapper = LobbyMapperImpl(UserMapperImpl()),
            moneyService = moneyService,
            eventPublisher = mock(ApplicationEventPublisher::class.java),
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
            seatCapture = seatCapture,
            fullSeats = fullSeats,
            self = mock(LobbyService::class.java),
        )

    private val creator = User(id = 7L, email = "creator@example.com", nickname = "creator", roles = listOf(UserRole.USER))
    private val acceptor = User(id = 8L, email = "acceptor@example.com", nickname = "acceptor", roles = listOf(UserRole.USER))

    @BeforeEach
    fun setUp() {
        // Stamped as the database would; the response DTO requires it.
        given(lobbyRepository.saveAndFlush(anyLobbyGame())).willAnswer {
            (it.arguments[0] as LobbyGame).apply { createdAt = createdAt ?: Date() }
        }

        // A public board is broadcast over the cached filter hash; an empty one keeps it a no-op.
        given(redisTemplate.opsForHash<Any, Any>()).willReturn(hashOps)
        given(hashOps.entries(anyText())).willReturn(mutableMapOf())
    }

    @Test
    fun `a Full create stores the creator's declaration`() {
        service.createGame(creator, createDto(recordable = true, screenCapable = true))

        val saved = savedBoard()
        val order = inOrder(lobbyRepository, seatCapture, moneyService)

        // The consent record commits with the board, and before its stake moves.
        order.verify(lobbyRepository).saveAndFlush(saved)
        order.verify(seatCapture).declare(saved, 7L, true)
        order.verify(moneyService).reserve(creator, saved.id, BigDecimal.TEN)
    }

    @Test
    fun `a Full accept stores the joiner's declaration`() {
        givenWaiting(recordable = true)

        service.acceptGame(acceptor, "g1", screenCapable = false)

        val saved = savedBoard()

        verify(seatCapture).declare(saved, 8L, false)
    }

    @Test
    fun `a matchmaking pairing stores both players' declarations`() {
        val lobby =
            service.createMatchmakingPairing(
                white = creator,
                black = acceptor,
                bet = BigDecimal.TEN,
                variant = GameVariant.CLASSIC,
                timeLimit = GameTimeLimit.LIMITED,
                timeMs = 600_000,
                timeIncrementMs = 0,
                recordable = true,
                whiteScreenCapable = true,
                blackScreenCapable = null,
            )

        verify(seatCapture).declare(lobby, 7L, true)
        verify(seatCapture).declare(lobby, 8L, null)
        // The search took the claim, and the pairing is that same seat.
        verifyNoInteractions(fullSeats)
    }

    @Test
    fun `a Full create by a player who holds a Full seat is refused before any money moves`() {
        willThrow(held()).given(fullSeats).requireNoneHeld(7L)

        assertHeld { service.createGame(creator, createDto(recordable = true, screenCapable = true)) }

        verifyNoInteractions(moneyService)
        verifyNoInteractions(seatCapture)
        verify(lobbyRepository, never()).saveAndFlush(anyLobbyGame())
        // Answered before any lock: a plain refusal never queues on the claim.
        verify(fullSeats, never()).claim(anyLong())
    }

    @Test
    fun `a Full accept by a player who holds a Full seat is refused before the board is locked`() {
        givenWaiting(recordable = true)
        willThrow(held()).given(fullSeats).requireNoneHeld(8L)

        assertHeld { service.acceptGame(acceptor, "g1", screenCapable = true) }

        verify(lobbyRepository, never()).findByIdForUpdate(anyText())
        verify(lobbyRepository, never()).saveAndFlush(anyLobbyGame())
        verify(fullSeats, never()).claim(anyLong())
        verifyNoInteractions(moneyService)
        verifyNoInteractions(seatCapture)
    }

    @Test
    fun `a Full seat is asked for again under the claim, before the board is written`() {
        service.createGame(creator, createDto(recordable = true, screenCapable = true))

        val order = inOrder(fullSeats, lobbyRepository)

        order.verify(fullSeats).requireNoneHeld(7L)
        order.verify(fullSeats).claim(7L)
        order.verify(fullSeats).requireNoneHeld(7L)
        order.verify(lobbyRepository).saveAndFlush(anyLobbyGame())
    }

    @Test
    fun `a Full seat taken while the creator waited for the claim refuses the create before the board is written`() {
        // Free before the claim, taken by the time it was granted.
        willDoNothing().willThrow(held()).given(fullSeats).requireNoneHeld(7L)

        assertHeld { service.createGame(creator, createDto(recordable = true, screenCapable = true)) }

        verify(fullSeats).claim(7L)
        verify(lobbyRepository, never()).saveAndFlush(anyLobbyGame())
        verifyNoInteractions(moneyService)
        verifyNoInteractions(seatCapture)
    }

    /**
     * The notification bell accepts a challenge with no declaration
     * (`NotificationService.accept`): the seat is stored as undeclared, and
     * the accept still meets the one-Full-seat rule — under the joiner's
     * claim, taken before the board's row lock.
     */
    @Test
    fun `an accept that declares nothing still meets the Full-seat rule`() {
        givenWaiting(recordable = true)

        service.acceptGame(acceptor, "g1")

        val order = inOrder(fullSeats, lobbyRepository)

        order.verify(fullSeats).requireNoneHeld(8L)
        order.verify(fullSeats).claim(8L)
        order.verify(fullSeats).requireNoneHeld(8L)
        order.verify(lobbyRepository).findByIdForUpdate("g1")

        val saved = savedBoard()

        verify(seatCapture).declare(saved, 8L, null)
    }

    @Test
    fun `an Off create or accept never asks the Full-seat guard`() {
        service.createGame(creator, createDto(recordable = false, screenCapable = true))

        givenWaiting(recordable = false)
        service.acceptGame(acceptor, "g1", screenCapable = true)

        verifyNoInteractions(fullSeats)
    }

    private fun createDto(
        recordable: Boolean,
        screenCapable: Boolean?,
    ) = LobbyGameCreateDto(
        bet = BigDecimal.TEN,
        time = 300_000,
        timeIncrement = 0,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = recordable,
        side = GameSideSelection.WHITE,
        type = GameType.PUBLIC,
        screenCapable = screenCapable,
    )

    /** A public board [creator] posted, waiting with them seated as white. */
    private fun givenWaiting(recordable: Boolean) {
        given(lobbyRepository.findRecordableById("g1")).willReturn(recordable)
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(
            LobbyGame(
                id = "g1",
                bet = BigDecimal.TEN,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = recordable,
                side = GameSideSelection.WHITE,
                whitePlayer = creator,
                creatorNickname = creator.nickname,
                type = GameType.PUBLIC,
                creator = creator,
            ),
        )
    }

    private fun held() =
        CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.FULL_TABLE_HELD, "You already have a Full table — finish or cancel it first")

    private fun assertHeld(block: () -> Unit) {
        assertThatThrownBy { block() }
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.FULL_TABLE_HELD)
    }

    private fun savedBoard(): LobbyGame {
        val saved = ArgumentCaptor.forClass(LobbyGame::class.java)

        verify(lobbyRepository).saveAndFlush(nn(saved.capture()))

        return saved.value
    }

    private fun anyLobbyGame(): LobbyGame = nn(any(LobbyGame::class.java))

    private fun anyText(): String = nn(anyString())

    private fun <T> nn(value: T?): T = value as T
}
