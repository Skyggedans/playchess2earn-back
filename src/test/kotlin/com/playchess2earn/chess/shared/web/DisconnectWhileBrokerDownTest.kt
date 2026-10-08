package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameDisconnectProperties
import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.GameTableService
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.game.TableSeats
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.UserPresenceRepository
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.AfterCommitListener
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.replica.ReplicaProperties
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.spectator.SpectatorPresenceService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import java.math.BigDecimal
import java.time.Instant

/**
 * A socket that closes while the relay has no broker (EG-509).
 *
 * A broker outage closes every client's socket at once, so this is the
 * disconnect it brings. Before EG-504 the presence frame was pushed inside
 * the disconnect listener and its refusal aborted the dispatch ("Error
 * publishing SessionDisconnectEvent"); now every step of the close is guarded,
 * and what is left to pin is that the close still does all of them, with the
 * real presence services on Redis, and that the frames it could not send are
 * counted as dropped rather than vanishing.
 *
 * The broker is up while the player connects and opens a board's audience,
 * and goes down just before the socket closes.
 */
class DisconnectWhileBrokerDownTest : RedisTest() {
    private val clock = MutableClock(Instant.parse("2026-10-08T12:00:00Z"))
    private val broker = BrokerDown(clock)
    private var brokerIsDown = false

    private val listener =
        AfterCommitListener(
            mock(EmailService::class.java),
            mock(LiveKitService::class.java),
            mock(RecordingService::class.java),
            broker.pushes,
        )

    /** The app's dispatch: outside a transaction the after-commit listener runs at once. */
    private val events =
        ApplicationEventPublisher { event ->
            if (brokerIsDown) {
                when (event) {
                    is StompSendEvent -> listener.onStompSend(event)
                    is StompSendToUserEvent -> listener.onStompSendToUser(event)
                }
            }
        }

    private val gameRepository = mock(GameRepository::class.java)
    private val tables = mock(GameTableService::class.java)
    private val replica = Replica(redisTemplate, ReplicaProperties(), clock)
    private val sessions = StompSessions()
    private val online = OnlinePresenceService(redisTemplate, mock(UserPresenceRepository::class.java), replica, clock)
    private val viewers = GameViewerCountService(redisTemplate)
    private val games =
        GamePresenceService(
            gameRepository,
            redisTemplate,
            events,
            GameDisconnectProperties(),
            mock(MaintenanceStatePort::class.java),
            online,
        )
    private val spectators = SpectatorPresenceService(tables, viewers, events, redisTemplate)

    private val outbound =
        object : MessageChannel {
            override fun send(
                message: Message<*>,
                timeout: Long,
            ): Boolean = true
        }

    private val denylist =
        TokenDenylistService(
            redisTemplate,
            JwtProperties(secretKey = "test-secret", accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
        )

    private val presence =
        SessionPresence(replica, sessions, online, games, spectators, viewers, RevokedSockets(sessions, denylist, outbound), clock)

    @Test
    fun `a player's socket closing while the broker is down closes everything, and its frames are counted as dropped`() {
        replica.refresh()
        given(gameRepository.findAllOfPlayer(eq(ALICE), anyList())).willReturn(listOf(boardOf(alice = GameSide.WHITE)))
        given(tables.seatsOf(WATCHED)).willReturn(TableSeats(WATCHED, "u8", "u9", recordable = false, isWaiting = false))

        presence.connected("s1", principal(ALICE))
        presence.joinAudience("s1", "sub-1", "/topic/game/$WATCHED/spectators")

        assertThat(viewers.count(GameViewerCountService.gameRoom(WATCHED))).isEqualTo(1)

        brokerIsDown = true

        assertThatCode { presence.disconnected("s1") }.doesNotThrowAnyException()

        assertThat(online.isOnline(ALICE)).`as`("gone from the table").isFalse()
        assertThat(games.offlineDeadlines(PLAYED)).`as`("her grace window").containsOnlyKeys(GameSide.WHITE)
        assertThat(online.departuresBefore(clock.instant().plusSeconds(3600))).`as`("departures left to retry").isEmpty()
        assertThat(viewers.count(GameViewerCountService.gameRoom(WATCHED))).`as`("the board she watched").isZero()
        assertThat(spectators.snapshot(WATCHED)).isEmpty()
        assertThat(replica.sessionUser(replica.id, "s1")).`as`("the session's index entry").isNull()

        // Her table's presence frame and the watched board's audience.
        assertThat(broker.dropped(StompPushes.BROKER_UNAVAILABLE)).isEqualTo(2.0)
    }

    private fun principal(id: Long) =
        UserPrincipal(User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER)))

    private fun boardOf(alice: GameSide): Game {
        val her = principal(ALICE).user
        val opponent = principal(2L).user

        return Game(
            id = PLAYED,
            lobby =
                LobbyGame(
                    id = PLAYED,
                    bet = BigDecimal("10"),
                    timeLimit = GameTimeLimit.LIMITED,
                    time = 180_000,
                    variant = GameVariant.CLASSIC,
                    recordable = true,
                    side = GameSideSelection.RANDOM,
                    creatorNickname = her.nickname,
                    type = GameType.PUBLIC,
                    creator = her,
                    whitePlayer = if (alice == GameSide.WHITE) her else opponent,
                    blackPlayer = if (alice == GameSide.WHITE) opponent else her,
                ),
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = GameStatus.PROGRESS,
        )
    }

    private companion object {
        const val ALICE = 1L
        const val PLAYED = "g1"
        const val WATCHED = "g2"
    }
}
