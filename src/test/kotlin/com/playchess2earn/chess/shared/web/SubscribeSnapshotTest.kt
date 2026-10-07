package com.playchess2earn.chess.shared.web

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.RunningGamesService
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGamePresenceDto
import com.playchess2earn.chess.notification.NotificationPriority
import com.playchess2earn.chess.notification.NotificationService
import com.playchess2earn.chess.notification.NotificationType
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.puzzle.PuzzleMode
import com.playchess2earn.chess.puzzle.PuzzleQueryService
import com.playchess2earn.chess.puzzle.PuzzleSessionStatus
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionStompDto
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.tournament.TournamentStatus
import com.playchess2earn.chess.tournament.dto.TournamentStandingsStompDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.dto.StompUserDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willAnswer
import org.mockito.Mockito.mock
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.converter.MappingJackson2MessageConverter
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler
import org.springframework.messaging.support.ExecutorSubscribableChannel
import org.springframework.messaging.support.MessageBuilder
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.web.socket.messaging.SessionSubscribeEvent
import java.util.Date

/**
 * What a SUBSCRIBE is answered with, and who hears the answer (EG-536).
 *
 * The client relies on getting the state of what it subscribed to, on that
 * subscription; nobody else in the room needs it. It used to be published to
 * the topic itself, so each spectator opening a board, a guest's included,
 * and each reconnect of a flapping client sent a full frame to every player
 * and spectator at the table, through Artemis to both replicas.
 *
 * Wired the way the app is: a real SimpleBroker behind the inbound channel,
 * the server's publications handed straight to it the way brokerChannel does,
 * and one recording channel for everything that leaves for a client. The
 * services' old broadcasts stay wired below, as the real ones publish, so a
 * listener that reached for them again would be heard by the other sessions.
 */
class SubscribeSnapshotTest {
    private val inbound = ExecutorSubscribableChannel()
    private val delivered = mutableListOf<Message<*>>()
    private val published = mutableListOf<Message<*>>()

    private val outbound =
        object : MessageChannel {
            override fun send(
                message: Message<*>,
                timeout: Long,
            ): Boolean = delivered.add(message)
        }

    private val broker = SimpleBrokerMessageHandler(inbound, outbound, ExecutorSubscribableChannel(), listOf("/topic"))

    private val brokerChannel =
        object : MessageChannel {
            override fun send(
                message: Message<*>,
                timeout: Long,
            ): Boolean {
                published.add(message)
                broker.handleMessage(message)

                return true
            }
        }

    private val socket =
        SimpMessagingTemplate(brokerChannel).apply {
            messageConverter = MappingJackson2MessageConverter().apply { objectMapper = jacksonObjectMapper() }
        }

    private val gameService = mock(GameService::class.java)
    private val gamePresenceService = mock(GamePresenceService::class.java)
    private val puzzleQueryService = mock(PuzzleQueryService::class.java)
    private val tournamentQueryService = mock(TournamentQueryService::class.java)
    private val notificationService = mock(NotificationService::class.java)
    private val runningGamesService = mock(RunningGamesService::class.java)

    private val listener =
        WebSocketEventListener(
            mock(ControllerAdvice::class.java),
            notificationService,
            gameService,
            runningGamesService,
            gamePresenceService,
            mock(SessionPresence::class.java),
            puzzleQueryService,
            tournamentQueryService,
            SubscriptionReplies(outbound, socket),
        )

    @BeforeEach
    fun startBroker() = broker.start()

    @AfterEach
    fun stopBroker() = broker.stop()

    @Test
    fun `a guest opening a board gets the board, and the players get nothing`() {
        given(gameService.snapshotOf("g1")).willReturn(BOARD)
        willAnswer { socket.convertAndSend("/topic/game/g1", BOARD) }.given(gameService).publishGameState("g1")

        newcomerSubscribes("/topic/game/g1", GUEST)

        assertAnsweredAlone("/topic/game/g1", "\"hm\":4")
    }

    @Test
    fun `a reconnecting client gets the table's presence, and the table gets nothing`() {
        given(gamePresenceService.snapshot("g1")).willReturn(PRESENCE)
        willAnswer { socket.convertAndSend("/topic/game/g1/presence", PRESENCE) }
            .given(gamePresenceService)
            .publishSnapshot("g1")

        newcomerSubscribes("/topic/game/g1/presence", GUEST)

        assertAnsweredAlone("/topic/game/g1/presence", "\"fd\":1234")
    }

    @Test
    fun `a player joining a puzzle session gets the scoreboard, and the field gets nothing`() {
        given(puzzleQueryService.sessionSnapshot("s1")).willReturn(PUZZLE)
        willAnswer { socket.convertAndSend("/topic/puzzle/session/s1", PUZZLE) }
            .given(puzzleQueryService)
            .publishSessionSnapshot("s1")

        newcomerSubscribes("/topic/puzzle/session/s1", USER_8)

        assertAnsweredAlone("/topic/puzzle/session/s1", "\"seatsTaken\":3")
    }

    @Test
    fun `a guest watching an arena gets the standings, and the arena gets nothing`() {
        given(tournamentQueryService.snapshotOf("t1")).willReturn(STANDINGS)
        willAnswer { socket.convertAndSend("/topic/tournament/t1", STANDINGS) }
            .given(tournamentQueryService)
            .sendSnapshot("t1")

        newcomerSubscribes("/topic/tournament/t1", GUEST)

        assertAnsweredAlone("/topic/tournament/t1", "\"boardsLive\":5")
    }

    @Test
    fun `a new tab gets the unread notifications, and the user's other tabs get nothing`() {
        given(notificationService.getAllUnread(8L)).willReturn(UNREAD)
        willAnswer { socket.convertAndSend("/topic/user/8/notifications", UNREAD) }
            .given(notificationService)
            .sendAllUnread(8L)

        newcomerSubscribes("/topic/user/8/notifications", USER_8)

        assertAnsweredAlone("/topic/user/8/notifications", "\"id\":41")
    }

    @Test
    fun `a new tab gets the running games, and the user's other tabs get nothing`() {
        given(runningGamesService.getRunningGames(8L)).willReturn(listOf(BOARD))
        willAnswer { socket.convertAndSend("/topic/user/8/running", listOf(BOARD)) }
            .given(runningGamesService)
            .sendRunningGames(8L)

        newcomerSubscribes("/topic/user/8/running", USER_8)

        assertAnsweredAlone("/topic/user/8/running", "\"hm\":4")
    }

    /**
     * Sessions a and b already follow [destination]; c subscribes to it, and
     * its SUBSCRIBE reaches the listener the way Spring hands it over.
     */
    private fun newcomerSubscribes(
        destination: String,
        who: Authentication,
    ) {
        for (session in listOf("a", "b", "c")) {
            connect(session, who)
            inbound.send(subscribe(session, destination, who))
        }

        delivered.clear()

        listener.handleWebSocketConnectListener(SessionSubscribeEvent(this, subscribe("c", destination, who), who))
    }

    private fun assertAnsweredAlone(
        destination: String,
        fragment: String,
    ) {
        assertThat(deliveredTo("a")).describedAs("frames to another session in the room").isEmpty()
        assertThat(deliveredTo("b")).describedAs("frames to another session in the room").isEmpty()
        assertThat(published).describedAs("publications to the broker").isEmpty()

        val answer = deliveredTo("c")

        assertThat(answer).describedAs("frames to the subscriber").hasSize(1)

        val headers = SimpMessageHeaderAccessor.wrap(answer.single())

        assertThat(headers.subscriptionId).isEqualTo("sub-c")
        assertThat(headers.destination).isEqualTo(destination)
        assertThat(String(answer.single().payload as ByteArray)).contains(fragment)
    }

    private fun subscribe(
        session: String,
        destination: String,
        who: Authentication,
    ): Message<ByteArray> {
        val accessor = SimpMessageHeaderAccessor.create(SimpMessageType.SUBSCRIBE)

        accessor.destination = destination
        accessor.user = who
        accessor.sessionId = session
        accessor.subscriptionId = "sub-$session"

        return MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)
    }

    /** SimpleBroker delivers only to a session it saw CONNECT. */
    private fun connect(
        session: String,
        who: Authentication,
    ) {
        val accessor = SimpMessageHeaderAccessor.create(SimpMessageType.CONNECT)

        accessor.user = who
        accessor.sessionId = session
        accessor.setHeader(SimpMessageHeaderAccessor.HEART_BEAT_HEADER, longArrayOf(0, 0))
        inbound.send(MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders))
    }

    private fun deliveredTo(session: String) =
        delivered.filter {
            SimpMessageHeaderAccessor.getMessageType(it.headers) == SimpMessageType.MESSAGE &&
                SimpMessageHeaderAccessor.getSessionId(it.headers) == session
        }

    private companion object {
        val GUEST: Authentication =
            AnonymousAuthenticationToken("key", "anonymousUser", listOf(SimpleGrantedAuthority(UserRole.ANONYMOUS.name)))

        val USER_8: Authentication =
            UserPrincipal(User(id = 8L, email = "u8@example.com", nickname = "u8", roles = listOf(UserRole.USER))).let {
                UsernamePasswordAuthenticationToken(it, "", it.authorities)
            }

        val BOARD = StompGameDto(id = "g1", fen = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1", halfMoves = 4)

        val PRESENCE = StompGamePresenceDto(id = "g1", whiteOnline = true, blackOnline = false, forfeitDeadline = 1234L)

        val PUZZLE =
            PuzzleSessionStompDto(
                id = "s1",
                mode = PuzzleMode.RUSH,
                status = PuzzleSessionStatus.RUNNING,
                seats = 4,
                seatsTaken = 3,
                startsAt = null,
                deadlineAt = null,
                serverNow = 0L,
                players = emptyList(),
            )

        val STANDINGS =
            TournamentStandingsStompDto(
                id = "t1",
                status = TournamentStatus.RUNNING,
                serverNow = 0L,
                startsAt = 0L,
                endsAt = 0L,
                playerCount = 12L,
                boardsLive = 5L,
                chatOnline = 0,
                version = 1L,
                standings = emptyList(),
            )

        val UNREAD =
            listOf(
                StompNotificationDto(
                    id = 41L,
                    type = NotificationType.GAME_ACCEPTED,
                    createdAt = Date(0),
                    toUser = StompUserDto(id = 8L, nickname = "u8", roles = listOf(UserRole.USER), enabled = true),
                    read = false,
                    priority = NotificationPriority.ACT_NOW,
                    link = "/game/g1",
                ),
            )
    }
}
