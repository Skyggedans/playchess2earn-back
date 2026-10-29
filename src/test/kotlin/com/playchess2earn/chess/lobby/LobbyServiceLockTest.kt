package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.lobby.dto.LobbyCommissionDto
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
import com.playchess2earn.chess.user.AccountLockSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.shared.geo.GeoGuard
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.util.Date

/**
 * The gameplay half of the account lock. A locked player keeps their session —
 * they must reach the lockout screen — so the enforcement lives here, at the
 * lobby's create/join boundaries, and returns 423 LOCKED.
 */
class LobbyServiceLockTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)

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
            userRepository = mock(UserRepository::class.java),
            accountLockProvider = accountLockProvider,
            recordingPolicy = RecordingPolicy(RecordingProperties(), AntiCheatProperties()),
            geoGuard = mock(GeoGuard::class.java),
            responsibleGuard = mock(ResponsibleGuard::class.java),
            limits = LobbyLimitsProperties(),
            antiCheat = AntiCheatProperties(),
            seatCapture = mock(SeatCaptureService::class.java),
            fullSeats = mock(FullSeatGuard::class.java),
            self = mock(LobbyService::class.java),
        )

    private fun user(id: Long? = 7L) = User(id = id, email = "a@example.com", nickname = "winged004", roles = listOf(UserRole.USER))

    private fun givenLocked() {
        given(accountLockProvider.lockFor(7L)).willReturn(
            AccountLockSnapshot(
                reason = "Engine assistance confirmed by Tribunal",
                caseId = 1531L,
                lockedAt = Date(),
                lockedUntil = null,
            ),
        )
    }

    private fun createDto() =
        LobbyGameCreateDto(
            bet = BigDecimal.TEN,
            time = 5,
            timeIncrement = 0,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.RANDOM,
            type = GameType.PUBLIC,
        )

    private fun assertLocked(block: () -> Unit) {
        assertThatThrownBy { block() }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Your account is locked")
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.LOCKED)

        // The guard is the first line: a locked user never reaches the data.
        verifyNoInteractions(lobbyRepository)
    }

    @Test
    fun `a locked account cannot create a game`() {
        givenLocked()

        assertLocked { service.createGame(user(), createDto()) }
    }

    @Test
    @GameRule("GR-PRES-09")
    fun `a locked account cannot accept a game`() {
        givenLocked()

        assertLocked { service.acceptGame(user(), "g1") }
    }

    @Test
    fun `a locked account cannot spend on commission`() {
        givenLocked()

        assertLocked { service.setGameCommission(user(), LobbyCommissionDto(id = "g1", commission = BigDecimal.ONE)) }
    }

    /**
     * The carve-out, and the reason it matters more than the throwing cases: a
     * locked player MUST be able to withdraw from pending challenges. Blocking
     * an exit strands their opponents and their stake. A future contributor will
     * read the guard, notice the gap and "fix" it into that bug — this test says
     * the gap is deliberate.
     */
    @Test
    fun `a locked account can still cancel a pending challenge`() {
        givenLocked()

        // Reaches the repository (and 404s there) rather than being turned away
        // at the guard — proof no lock check runs on the exit path.
        assertThatThrownBy { service.cancelGame(user(), "g1") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Lobby not found")
    }

    /**
     * getAuthenticatedUser's String-principal branch hands back a transient,
     * unsaved User with a null id. That path must not NPE inside the guard.
     */
    @Test
    fun `a transient user with no id is treated as unlocked`() {
        assertThatThrownBy { service.acceptGame(user(id = null), "g1") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("not found")

        verifyNoInteractions(accountLockProvider)
    }

    @Test
    fun `an unlocked account is not turned away`() {
        given(accountLockProvider.lockFor(7L)).willReturn(null)

        assertThatThrownBy { service.acceptGame(user(), "g1") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("not found")
    }
}
