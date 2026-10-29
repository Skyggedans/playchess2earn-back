package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.shared.geo.GeoGuard
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import java.math.BigDecimal
import java.util.Date

/**
 * The per-pair ceiling on staked direct challenges.
 *
 * A rate limit, not an accusation. Two people who enjoy playing each other are
 * nowhere near ten staked boards a day against that one opponent; a pair using
 * the platform to move money between two accounts is well past it. Raising the
 * cost is worth more here than catching it afterwards.
 */
class LobbyPairLimitTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val limits = LobbyLimitsProperties()

    private fun service(properties: LobbyLimitsProperties = limits) =
        LobbyService(
            lobbyRepository = lobbyRepository,
            lobbyMapper = mock(LobbyMapper::class.java),
            moneyService = mock(MoneyService::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            objectMapper = mock(ObjectMapper::class.java),
            redisTemplate = redisTemplate,
            userService = mock(UserService::class.java),
            userRepository = userRepository,
            accountLockProvider = accountLockProvider,
            recordingPolicy = RecordingPolicy(RecordingProperties(enforceForStakes = false), AntiCheatProperties()),
            geoGuard = mock(GeoGuard::class.java),
            responsibleGuard = mock(ResponsibleGuard::class.java),
            limits = properties,
            antiCheat = AntiCheatProperties(),
            seatCapture = mock(SeatCaptureService::class.java),
            fullSeats = mock(FullSeatGuard::class.java),
            self = mock(LobbyService::class.java),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val challenger = User(id = 7L, email = "a@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val opponent = User(id = 9L, email = "b@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    private fun challenge(bet: String = "10") =
        LobbyGameCreateDto(
            bet = BigDecimal(bet),
            time = 180_000,
            timeIncrement = 0,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.RANDOM,
            type = GameType.CHALLENGE,
            nicknameToChallenge = "bob",
        )

    private fun playedTogether(count: Long) {
        given(accountLockProvider.lockFor(anyLong())).willReturn(null)
        given(userRepository.findByNickname("bob")).willReturn(opponent)
        given(lobbyRepository.countStakedPairGamesSince(anyLong(), anyLong(), nn(any(Date::class.java))))
            .willReturn(count)
    }

    @Test
    fun `a staked challenge under the daily cap is allowed through`() {
        playedTogether(limits.maxStakedChallengesPerPairPerDay - 1L)

        // Passes the cap and fails later, at the repository — which is the proof
        // it was not turned away by this guard.
        assertThatThrownBy { service().createGame(challenger, challenge()) }
            .isNotInstanceOf(ApiException::class.java)
            .isNotNull()
    }

    @Test
    fun `the one past the daily cap is refused`() {
        playedTogether(limits.maxStakedChallengesPerPairPerDay.toLong())

        assertThatThrownBy { service().createGame(challenger, challenge()) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("too many times today")
    }

    @Test
    fun `a casual challenge is never capped`() {
        // The limit exists because money moves, so a game with no stake is not
        // its business however often it is played.
        playedTogether(9_999L)

        assertThatThrownBy { service().createGame(challenger, challenge(bet = "0")) }
            .isNotInstanceOf(ApiException::class.java)
            .isNotNull()
    }

    @Test
    fun `the cap counts this pair, not the challenger's day`() {
        // The query is symmetric on the two accounts and takes both ids, so a
        // busy player is not throttled by games against everybody else.
        playedTogether(0L)

        assertThatThrownBy { service().createGame(challenger, challenge()) }.isNotNull()

        verify(lobbyRepository).countStakedPairGamesSince(
            nn(org.mockito.ArgumentMatchers.eq(7L)),
            nn(org.mockito.ArgumentMatchers.eq(9L)),
            nn(any(Date::class.java)),
        )
    }

    @Test
    fun `the cap can be switched off entirely`() {
        given(accountLockProvider.lockFor(anyLong())).willReturn(null)
        given(userRepository.findByNickname("bob")).willReturn(opponent)

        assertThatThrownBy {
            service(LobbyLimitsProperties(enabled = false)).createGame(challenger, challenge())
        }.isNotInstanceOf(ApiException::class.java)

        verify(lobbyRepository, never())
            .countStakedPairGamesSince(anyLong(), anyLong(), nn(any(Date::class.java)))
    }
}
