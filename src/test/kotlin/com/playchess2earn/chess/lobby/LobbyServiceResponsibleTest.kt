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
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.math.BigDecimal

/**
 * A limit a player set for themselves has to stop the money, not merely grey
 * out a button. Same shape as [LobbyServiceGeoTest], for the same reason.
 */
@Suppress("UNCHECKED_CAST")
class LobbyServiceResponsibleTest {
    private val moneyService = mock(MoneyService::class.java)
    private val responsibleGuard = mock(ResponsibleGuard::class.java)
    private val lobbyRepository = mock(LobbyRepository::class.java)

    private val service = LobbyService(
        lobbyRepository = lobbyRepository,
        lobbyMapper = mock(LobbyMapper::class.java),
        moneyService = moneyService,
        eventPublisher = mock(ApplicationEventPublisher::class.java),
        objectMapper = mock(ObjectMapper::class.java),
        redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>,
        userService = mock(UserService::class.java),
        userRepository = mock(UserRepository::class.java),
        accountLockProvider = mock(AccountLockProvider::class.java),
        recordingPolicy = RecordingPolicy(RecordingProperties(), AntiCheatProperties()),
        geoGuard = mock(GeoGuard::class.java),
        responsibleGuard = responsibleGuard,
        limits = LobbyLimitsProperties(),
        antiCheat = AntiCheatProperties(),
        seatCapture = mock(SeatCaptureService::class.java),
        fullSeats = mock(FullSeatGuard::class.java),
        self = mock(LobbyService::class.java),
    )

    private fun <T> nn(value: T?): T = value as T

    private val user = User(
        id = 7L,
        email = "alex@x.com",
        nickname = "alex",
        roles = listOf(UserRole.USER),
    )

    private fun createDto(bet: String) = LobbyGameCreateDto(
        bet = BigDecimal(bet),
        time = 300,
        timeIncrement = 0,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = true,
        side = GameSideSelection.RANDOM,
        type = GameType.PUBLIC,
    )

    private fun refuse(code: ApiErrorCode) {
        willThrow(
            CodedApiException(HttpStatus.CONFLICT, code, "nope"),
        ).given(responsibleGuard).requireStakeAllowed(nn(anyLong()), nn(any(BigDecimal::class.java)))
    }

    @Test
    fun `a stake over the player's own cap never reaches the ledger`() {
        refuse(ApiErrorCode.RG_STAKE_LIMIT)

        val thrown = assertThrows(CodedApiException::class.java) {
            service.createGame(user, createDto("50"))
        }

        assertThat(thrown.code).isEqualTo(ApiErrorCode.RG_STAKE_LIMIT)
        verifyNoInteractions(moneyService)
        // Nothing is written either: a refused game must leave no row behind.
        verifyNoInteractions(lobbyRepository)
    }

    @Test
    fun `a reached loss limit stops a new money game before any escrow`() {
        refuse(ApiErrorCode.RG_LOSS_LIMIT)

        assertThrows(CodedApiException::class.java) { service.createGame(user, createDto("5")) }

        verifyNoInteractions(moneyService)
    }

    @Test
    fun `a timeout stops a new money game`() {
        refuse(ApiErrorCode.RG_TIMEOUT_ACTIVE)

        val thrown = assertThrows(CodedApiException::class.java) {
            service.createGame(user, createDto("5"))
        }

        assertThat(thrown.code).isEqualTo(ApiErrorCode.RG_TIMEOUT_ACTIVE)
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `the guard is asked about every staked game, with the stake being posted`() {
        refuse(ApiErrorCode.RG_STAKE_LIMIT)

        assertThrows(CodedApiException::class.java) { service.createGame(user, createDto("25")) }

        verify(responsibleGuard).requireStakeAllowed(7L, BigDecimal("25"))
    }
}
