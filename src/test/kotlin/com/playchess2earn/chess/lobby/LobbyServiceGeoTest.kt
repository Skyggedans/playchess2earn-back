package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.math.BigDecimal


/**
 * The wall has to stop money moving, not merely decorate the screen.
 */
@Suppress("UNCHECKED_CAST")
class LobbyServiceGeoTest {

    private val moneyService = mock(MoneyService::class.java)
    private val geoGuard = mock(GeoGuard::class.java)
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
        geoGuard = geoGuard,
        responsibleGuard = mock(ResponsibleGuard::class.java),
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

    private fun refuse() {
        willThrow(
            CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.GEO_BLOCKED, "nope"),
        ).given(geoGuard).requireStakesAllowed(nn(any(BigDecimal::class.java)))
    }

    private val creator =
        User(
            id = 9L,
            email = "sam@x.com",
            nickname = "sam",
            roles = listOf(UserRole.USER),
        )

    private fun waiting(bet: String) =
        LobbyGame(
            id = "g1",
            bet = BigDecimal(bet),
            time = 300,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = true,
            side = GameSideSelection.RANDOM,
            creatorNickname = creator.nickname,
            type = GameType.PUBLIC,
            creator = creator,
            whitePlayer = creator,
        )

    @Test
    fun `posting a staked game from a refused region never reaches the money service`() {
        refuse()

        val ex = assertThrows(CodedApiException::class.java) {
            service.createGame(user, createDto("5"))
        }

        assertThat(ex.code).isEqualTo(ApiErrorCode.GEO_BLOCKED)
        verifyNoInteractions(moneyService)
        // And nothing is written either — a refused game must leave no row.
        verifyNoInteractions(lobbyRepository)
    }

    /**
     * The owner's decision of 2026-10-02 (EG-491): a staked series keeps the
     * admission its first round was given, and `GAME_MAX_STAKED_ROUNDS` caps
     * how long it runs. The next round is asked everything a join is asked
     * but the region — and stays unasked even once the guard has an address
     * to refuse, as it would if a STOMP session ever carried its client's.
     */
    @Test
    fun `a refused region stops a join, not the next round of a staked series`() {
        refuse()
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(waiting(bet = "5"))
        given(moneyService.hasMoneyOnBalance(user, BigDecimal("5"))).willReturn(true)

        assertThatCode { service.requireMayStake(user, BigDecimal("5")) }.doesNotThrowAnyException()
        verifyNoInteractions(geoGuard)

        val join = assertThrows(CodedApiException::class.java) { service.acceptGame(user, "g1") }

        assertThat(join.code).isEqualTo(ApiErrorCode.GEO_BLOCKED)
    }
}
