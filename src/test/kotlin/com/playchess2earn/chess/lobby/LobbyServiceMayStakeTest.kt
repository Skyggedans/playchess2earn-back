package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.AccountLockSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.util.Date

/**
 * What a stake taken on a board already played is checked against.
 *
 * A staked rematch escrows both stakes again (GR-SCORE-08), which makes every
 * further round a new wager: a player who could not join a new board for that
 * stake — locked, over a loss limit, self-excluded, short of the money — must
 * not be able to keep staking through the rematch button either.
 */
@Suppress("UNCHECKED_CAST")
class LobbyServiceMayStakeTest {
    private val moneyService = mock(MoneyService::class.java)
    private val responsibleGuard = mock(ResponsibleGuard::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)

    private val service =
        LobbyService(
            lobbyRepository = mock(LobbyRepository::class.java),
            lobbyMapper = mock(LobbyMapper::class.java),
            moneyService = moneyService,
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            objectMapper = mock(ObjectMapper::class.java),
            redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>,
            userService = mock(UserService::class.java),
            userRepository = mock(UserRepository::class.java),
            accountLockProvider = accountLockProvider,
            recordingPolicy = RecordingPolicy(RecordingProperties(), AntiCheatProperties()),
            geoGuard = mock(GeoGuard::class.java),
            responsibleGuard = responsibleGuard,
            limits = LobbyLimitsProperties(),
            antiCheat = AntiCheatProperties(),
            seatCapture = mock(SeatCaptureService::class.java),
            fullSeats = mock(FullSeatGuard::class.java),
            self = mock(LobbyService::class.java),
        )

    private val user = User(id = 7L, email = "alex@x.com", nickname = "alex", roles = listOf(UserRole.USER))
    private val stake = BigDecimal("10")

    @Test
    fun `a player with the money and no limit in the way may stake`() {
        given(moneyService.hasMoneyOnBalance(user, stake)).willReturn(true)

        assertThatCode { service.requireMayStake(user, stake) }.doesNotThrowAnyException()
    }

    @Test
    fun `a balance short of the stake is refused`() {
        given(moneyService.hasMoneyOnBalance(user, stake)).willReturn(false)

        val refused = catchThrowableOfType(ApiException::class.java) { service.requireMayStake(user, stake) }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `a limit the player set stops the stake`() {
        given(moneyService.hasMoneyOnBalance(user, stake)).willReturn(true)
        willThrow(CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.RG_LOSS_LIMIT, "Daily loss limit reached"))
            .given(responsibleGuard)
            .requireStakeAllowed(7L, stake)

        val refused = catchThrowableOfType(CodedApiException::class.java) { service.requireMayStake(user, stake) }

        assertThat(refused.code).isEqualTo(ApiErrorCode.RG_LOSS_LIMIT)
    }

    @Test
    fun `a locked account may not stake`() {
        given(moneyService.hasMoneyOnBalance(user, stake)).willReturn(true)
        given(accountLockProvider.lockFor(7L))
            .willReturn(AccountLockSnapshot(reason = "fair play", caseId = null, lockedAt = Date(), lockedUntil = null))

        val refused = catchThrowableOfType(ApiException::class.java) { service.requireMayStake(user, stake) }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.LOCKED)
    }
}
