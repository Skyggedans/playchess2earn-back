package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.lobby.dto.LobbyFilterDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.UserPresence
import com.playchess2earn.chess.presence.UserPresenceRepository
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.replica.ReplicaProperties
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.web.socket.messaging.DefaultSimpUserRegistry
import java.math.BigDecimal
import java.time.Instant
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/**
 * The online dots on lobby rows and frames, read on a replica that holds none
 * of the players' sockets (EG-511).
 *
 * Spring's `SimpUserRegistry` knows only the sessions of its own JVM. With two
 * replicas and no affinity, a list served by the replica that does not hold
 * the creator's socket showed a connected creator offline, with a stale "last
 * seen". Presence lives in Redis, shared by every replica; the flags are read
 * from there, once for a whole page.
 *
 * Two replicas share one Redis: [here] serves the list and its own registry is
 * empty, [there] holds the sockets. The mapper is wired by Spring, exactly as
 * on [here].
 */
@Suppress("UNCHECKED_CAST")
class LobbyOnlineFlagsTest : RedisTest() {
    private val clock = MutableClock(Instant.parse("2026-10-12T12:00:00Z"))
    private val roundTrips = AtomicInteger()
    private val here = Replica(redisTemplate, ReplicaProperties(), clock)
    private val there = Replica(redisTemplate, ReplicaProperties(), clock)
    private val stamps = mock(UserPresenceRepository::class.java)
    private val presenceHere = OnlinePresenceService(countingTemplate(roundTrips), stamps, here, clock)
    private val presenceThere = OnlinePresenceService(redisTemplate, stamps, there, clock)

    private val context =
        AnnotationConfigApplicationContext().apply {
            register(UserMapperImpl::class.java, LobbyMapperImpl::class.java)
            registerBean(OnlinePresenceService::class.java, Supplier { presenceHere })
            // This replica's own sessions: none of the players' sockets.
            registerBean(SimpUserRegistry::class.java, Supplier { DefaultSimpUserRegistry() })
            refresh()
        }
    private val mapper = context.getBean(LobbyMapper::class.java)

    private val lobbyRepository = mock(LobbyRepository::class.java)

    private val service =
        LobbyService(
            lobbyRepository = lobbyRepository,
            lobbyMapper = mapper,
            moneyService = mock(MoneyService::class.java),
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
            seatCapture = mock(SeatCaptureService::class.java),
            fullSeats = mock(FullSeatGuard::class.java),
            self = mock(LobbyService::class.java),
        )

    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun bothReplicasAlive() {
        here.refresh()
        there.refresh()
    }

    @AfterEach
    fun closeContext() {
        context.close()
    }

    private fun user(id: Long) = User(id = id, email = "u$id@x", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun board(
        id: String,
        creator: User,
        white: User? = null,
        black: User? = null,
    ) = LobbyGame(
        id = id,
        bet = BigDecimal.ZERO,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        whitePlayer = white,
        blackPlayer = black,
        status = if (white != null) LobbyGameStatus.ACCEPTED else LobbyGameStatus.WAIT,
        creatorNickname = creator.nickname,
        acceptedNickname = (if (white == creator) black else white)?.nickname,
        type = GameType.PUBLIC,
        creator = creator,
    ).also { it.createdAt = Date.from(clock.instant()) }

    @Test
    fun `a creator connected only to the other replica reads online on this one, on the row and on the frame`() {
        val creator = user(1)
        val board = board("b1", creator)

        presenceThere.markOnline(1L, "creator-tab")

        val row = mapper.mapToDto(board)

        assertThat(row.creatorOnline).isTrue()
        assertThat(row.creator.presence?.online).isTrue()
        assertThat(row.creator.presence?.lastSeenAt).isNull()

        val frame = mapper.mapToStompDto(board)

        assertThat(frame.creatorOnline).isTrue()
        assertThat(frame.creator?.lastSeenAt).isNull()
    }

    @Test
    fun `the seated players read online wherever their sockets are, and an absent one reads offline`() {
        val white = user(2)
        val black = user(3)
        val board = board("b2", white, white = white, black = black)

        presenceThere.markOnline(2L, "white-tab")

        val row = mapper.mapToDto(board)

        assertThat(row.whitePlayerOnline).isTrue()
        assertThat(row.blackPlayerOnline).isFalse()

        presenceThere.markOnline(3L, "black-tab")

        val frame = mapper.mapToStompDto(board)

        assertThat(frame.whitePlayerOnline).isTrue()
        assertThat(frame.blackPlayerOnline).isTrue()
    }

    @Test
    fun `a page of boards asks Redis once and reads the stamps once, whatever its length`() {
        val creators = (11L..16L).map { user(it) }
        val boards = creators.mapIndexed { i, c -> board("p$i", c) } + board("p6", creators[0], white = creators[0], black = creators[3])

        // 11, 13, 15 on the other replica, 12 on this one, 14 and 16 away.
        listOf(11L, 13L, 15L).forEach { presenceThere.markOnline(it, "tab-$it") }
        presenceHere.markOnline(12L, "tab-12")

        val away14 = Instant.parse("2026-10-12T11:00:00Z")
        val away16 = Instant.parse("2026-10-12T10:00:00Z")

        given(stamps.findAllById(nn(any()))).willReturn(listOf(UserPresence(14L, away14), UserPresence(16L, away16)))
        given(lobbyRepository.filter(nn(any(Pageable::class.java)), nn(any(LobbyFilterDto::class.java))))
            .willReturn(PageImpl(boards, PageRequest.of(0, 20), boards.size.toLong()))

        roundTrips.set(0)

        val rows = service.getGames(null, PageRequest.of(0, 20), LobbyFilterDto()).page.content

        assertThat(roundTrips.get()).describedAs("Redis round trips for the page's flags").isEqualTo(1)
        verify(stamps, times(1)).findAllById(nn(any()))
        verify(stamps, never()).findById(nn(any()))

        assertThat(rows.map { it.creator.nickname to it.creatorOnline }).containsExactly(
            "u11" to true,
            "u12" to true,
            "u13" to true,
            "u14" to false,
            "u15" to true,
            "u16" to false,
            "u11" to true,
        )
        assertThat(rows.map { it.creator.presence?.lastSeenAt }).containsExactly(
            null,
            null,
            null,
            away14.toEpochMilli(),
            null,
            away16.toEpochMilli(),
            null,
        )
        assertThat(rows.last().whitePlayerOnline).isTrue()
        assertThat(rows.last().blackPlayerOnline).isFalse()
    }
}
