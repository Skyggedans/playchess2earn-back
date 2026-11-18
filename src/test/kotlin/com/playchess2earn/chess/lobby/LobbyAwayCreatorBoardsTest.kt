package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.lobby.dto.StompLobbyGameDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.presence.OnlinePresenceService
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
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.eq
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
 * Boards whose creator has gone (EG-780).
 *
 * A player joined YrdDU9vJ, a board posted almost a day earlier by an account
 * that had long left the site, and sat on "BlitzBaron has 0:24 to make the
 * first move" until the first-move timer aborted it. A board now leaves the
 * lobby once its creator has had no live session for
 * `lobby.stale.creator-away-after`, cancelled the way its creator would cancel
 * it: the stake comes back through the same `cancelReserve`, and the lobby
 * topic is told the board is gone.
 */
class LobbyAwayCreatorBoardsTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val lobbyMapper = mock(LobbyMapper::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val presence = mock(OnlinePresenceService::class.java)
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

    private val sweepOverMocks = LobbyAwayCreatorSweep(lobbyRepository, self, presence)
    private val sweepOverService = LobbyAwayCreatorSweep(lobbyRepository, service, presence)

    private val now = Instant.parse("2026-11-19T12:00:00Z")
    private val grace = Duration.ofSeconds(60)

    private val ghost = User(id = 5L, email = "g@example.com", nickname = "ghost", roles = listOf(UserRole.USER))
    private val here = User(id = 6L, email = "h@example.com", nickname = "here", roles = listOf(UserRole.USER))

    private fun <T> nn(value: T?): T = value as T

    private fun board(
        id: String = "g1",
        creator: User = ghost,
        status: LobbyGameStatus = LobbyGameStatus.WAIT,
        age: Duration = Duration.ofHours(20),
    ) = LobbyGame(
        id = id,
        bet = BigDecimal.TEN,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        status = status,
        creatorNickname = creator.nickname,
        type = GameType.PUBLIC,
        creator = creator,
    ).apply { createdAt = Date.from(now.minus(age)) }

    private fun listed(vararg boards: LobbyGame) {
        given(lobbyRepository.findWaitingIdsCreatedBefore(nn(any(Date::class.java)), nn(any(Pageable::class.java))))
            .willReturn(boards.map { it.id })
        given(lobbyRepository.findAllById(boards.map { it.id })).willReturn(boards.toList())
        boards.forEach { given(lobbyRepository.findByIdForUpdate(it.id)).willReturn(it) }
    }

    private fun online(vararg users: User) {
        val ids = users.mapNotNull { it.id }.toSet()

        given(presence.areOnline(anyCollection())).willReturn(ids)
        ids.forEach { given(presence.isOnline(it)).willReturn(true) }
    }

    private fun cancellable() {
        given(lobbyRepository.saveAndFlush(nn(any(LobbyGame::class.java)))).willAnswer { it.arguments[0] }
        given(lobbyMapper.mapToStompDto(nn(any(LobbyGame::class.java)))).willReturn(mock(StompLobbyGameDto::class.java))
        given(userRepository.findByNickname("ghost")).willReturn(ghost)
    }

    @Test
    fun `a board whose creator has been offline past the grace is cancelled, its stake released and the lobby told`() {
        listed(board())
        online()
        given(presence.lastSeenAt(anyCollection())).willReturn(mapOf(5L to now.minus(Duration.ofHours(19))))
        given(presence.lastSeenAt(5L)).willReturn(now.minus(Duration.ofHours(19)))
        cancellable()

        assertThat(sweepOverService.expireAwayCreatorGames(now, grace)).isEqualTo(1)

        verify(moneyService).cancelReserve("g1")

        val saved = ArgumentCaptor.forClass(LobbyGame::class.java)
        verify(lobbyRepository).saveAndFlush(saved.capture())
        assertThat(saved.value.status).isEqualTo(LobbyGameStatus.CANCELED)

        val events = ArgumentCaptor.forClass(Any::class.java)
        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture())

        assertThat(events.allValues.filterIsInstance<StompSendEvent>().map { it.destination }).contains("/topic/lobby")
        assertThat(events.allValues).contains(LobbyGameCanceledEvent(5L, "g1"))
    }

    @Test
    fun `a board whose creator is online stays in the lobby`() {
        listed(board(creator = here))
        online(here)
        given(presence.lastSeenAt(anyCollection())).willReturn(emptyMap())

        assertThat(sweepOverService.expireAwayCreatorGames(now, grace)).isEqualTo(0)

        verify(moneyService, never()).cancelReserve("g1")
        verify(lobbyRepository, never()).findByIdForUpdate("g1")
    }

    @Test
    fun `a creator who left only moments ago keeps the board until the grace is up`() {
        listed(board())
        online()
        given(presence.lastSeenAt(anyCollection())).willReturn(mapOf(5L to now.minusSeconds(20)))

        assertThat(sweepOverService.expireAwayCreatorGames(now, grace)).isEqualTo(0)

        verify(moneyService, never()).cancelReserve("g1")
    }

    @Test
    fun `only the boards of creators who are away are cancelled, one transaction each`() {
        val gone = board(id = "g1", creator = ghost)
        val waited = board(id = "g2", creator = here)

        listed(gone, waited)
        online(here)
        given(presence.lastSeenAt(anyCollection())).willReturn(mapOf(5L to now.minus(Duration.ofHours(2))))
        given(self.expireGameIf(nn(any(String::class.java)), nn(any()))).willReturn(true)

        assertThat(sweepOverMocks.expireAwayCreatorGames(now, grace)).isEqualTo(1)

        verify(self).expireGameIf(nn(eq("g1")), nn(any()))
        verify(self, never()).expireGameIf(nn(eq("g2")), nn(any()))
    }

    @Test
    fun `a creator who came back while the sweep waited for the row lock keeps the board`() {
        listed(board())
        given(presence.areOnline(anyCollection())).willReturn(emptySet())
        given(presence.lastSeenAt(anyCollection())).willReturn(emptyMap())
        // Back by the time the board is read again under its lock.
        given(presence.isOnline(5L)).willReturn(true)

        assertThat(sweepOverService.expireAwayCreatorGames(now, grace)).isEqualTo(0)

        verify(moneyService, never()).cancelReserve("g1")
    }

    @Test
    fun `a board joined or cancelled before its turn under the lock is left alone`() {
        listed(board(status = LobbyGameStatus.ACCEPTED))
        online()
        given(presence.lastSeenAt(anyCollection())).willReturn(emptyMap())

        assertThat(sweepOverService.expireAwayCreatorGames(now, grace)).isEqualTo(0)

        verify(moneyService, never()).cancelReserve("g1")
    }
}
