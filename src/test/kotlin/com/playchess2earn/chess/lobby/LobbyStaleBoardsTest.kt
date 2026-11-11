package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.lobby.dto.StompLobbyGameDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.LobbyGameCanceledEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.Pageable
import org.springframework.data.redis.core.RedisTemplate
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Boards nobody came to (EG-721).
 *
 * An open board had no end: its creator's stake stayed frozen and its row
 * stayed in the lobby for as long as nobody pressed Cancel. The stand's lobby
 * was a page of boards waiting two to four thousand hours, each one a Join
 * button leading to a player who left months ago. A board that has waited
 * longer than `lobby.stale.expire-after` is now cancelled the way its creator
 * would cancel it: the stake comes back, the row leaves the lobby.
 */
class LobbyStaleBoardsTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val lobbyMapper = mock(LobbyMapper::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val self = mock(LobbyService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val service =
        LobbyService(
            lobbyRepository = lobbyRepository,
            lobbyMapper = lobbyMapper,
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
            self = self,
        )

    private val now = Instant.parse("2026-11-11T12:00:00Z")
    private val cutoff = now.minus(Duration.ofHours(24))

    private val ghost = User(id = 5L, email = "g@example.com", nickname = "ghost", roles = listOf(UserRole.USER))

    private fun <T> nn(value: T?): T = value as T

    private fun board(
        status: LobbyGameStatus = LobbyGameStatus.WAIT,
        age: Duration = Duration.ofHours(30),
    ) = LobbyGame(
        id = "g1",
        bet = BigDecimal.TEN,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        status = status,
        creatorNickname = "ghost",
        type = GameType.PUBLIC,
        creator = ghost,
    ).apply { createdAt = Date.from(now.minus(age)) }

    @Test
    fun `the sweep expires each board that has waited too long, one transaction each`() {
        given(lobbyRepository.findWaitingIdsCreatedBefore(nn(any(Date::class.java)), nn(any(Pageable::class.java))))
            .willReturn(listOf("g1", "g2"))
        given(self.expireGame("g1", cutoff)).willReturn(true)
        given(self.expireGame("g2", cutoff)).willReturn(false)

        assertThat(service.expireStaleGames(cutoff)).isEqualTo(1)

        verify(self).expireGame("g1", cutoff)
        verify(self).expireGame("g2", cutoff)
    }

    @Test
    fun `an expired board is cancelled as its creator would cancel it - stake back, row out of the lobby`() {
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(board())
        given(lobbyRepository.saveAndFlush(nn(any(LobbyGame::class.java)))).willAnswer { it.arguments[0] }
        given(lobbyMapper.mapToStompDto(nn(any(LobbyGame::class.java)))).willReturn(mock(StompLobbyGameDto::class.java))
        given(userRepository.findByNickname("ghost")).willReturn(ghost)

        assertThat(service.expireGame("g1", cutoff)).isTrue()

        verify(moneyService).cancelReserve("g1")

        val saved = ArgumentCaptor.forClass(LobbyGame::class.java)
        verify(lobbyRepository).saveAndFlush(saved.capture())
        assertThat(saved.value.status).isEqualTo(LobbyGameStatus.CANCELED)

        val events = ArgumentCaptor.forClass(Any::class.java)
        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture())

        assertThat(events.allValues).hasAtLeastOneElementOfType(StompSendEvent::class.java)
        assertThat(events.allValues).contains(LobbyGameCanceledEvent(5L, "g1"))
    }

    @Test
    fun `a board joined, cancelled or still young by the time its turn comes is left alone`() {
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(board(status = LobbyGameStatus.ACCEPTED))

        assertThat(service.expireGame("g1", cutoff)).isFalse()

        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(board(age = Duration.ofHours(2)))

        assertThat(service.expireGame("g1", cutoff)).isFalse()

        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(null)

        assertThat(service.expireGame("g1", cutoff)).isFalse()

        verify(moneyService, never()).cancelReserve("g1")
    }
}
