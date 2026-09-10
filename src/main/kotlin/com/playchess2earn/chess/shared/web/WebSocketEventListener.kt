package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.game.GameException
import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.game.RunningGamesService
import com.playchess2earn.chess.notification.NotificationService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.puzzle.PuzzleQueryService
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.spectator.SpectatorPresenceService
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.scheduling.annotation.Async
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.web.socket.messaging.SessionConnectedEvent
import org.springframework.web.socket.messaging.SessionDisconnectEvent
import org.springframework.web.socket.messaging.SessionSubscribeEvent
import org.springframework.web.socket.messaging.SessionUnsubscribeEvent
import java.util.regex.Pattern

@Component
class WebSocketEventListener(
    private val controllerAdvice: ControllerAdvice,
    private val notificationService: NotificationService,
    private val gameService: GameService,
    private val runningGamesService: RunningGamesService,
    private val gameViewerCountService: GameViewerCountService,
    private val spectatorPresenceService: SpectatorPresenceService,
    private val onlinePresenceService: OnlinePresenceService,
    private val gamePresenceService: GamePresenceService,
    private val puzzleQueryService: PuzzleQueryService,
    private val tournamentQueryService: TournamentQueryService,
) {
    private val log = LoggerFactory.getLogger(WebSocketEventListener::class.java)

    @EventListener
    @Async("subscribeExecutor")
    fun handleWebSocketConnectListener(event: SessionSubscribeEvent) {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = stompAccessor.sessionId
        val destination = stompAccessor.destination
        val urlParts = destination?.split("/")

        // Deliberately outside the authenticated block below: the arena
        // scoreboard is public, so a guest watching a running tournament needs
        // its bearings too, and would otherwise sit on an empty board until the
        // next score change.
        if (urlParts != null && areUrlsEqual(destination, TOPIC_TOURNAMENT_PATTERN)) {
            try {
                tournamentQueryService.sendSnapshot(urlParts.last())
            } catch (e: Exception) {
                log.info("Unable to publish tournament snapshot: {}", e.message)
            }
        }

        // Also outside the authenticated block, and for the same reason: watching
        // is public, so a signed-out visitor is a viewer like any other. The
        // named spectator list below still only sees accounts -- this is the
        // headcount, which has no names in it.
        if (urlParts != null && areUrlsEqual(destination, TOPIC_GAME_SPECTATORS_PATTERN)) {
            val gameId = urlParts[urlParts.size - 2]

            gameViewerCountService.join(
                room = GameViewerCountService.gameRoom(gameId),
                sessionId = sessionId,
                subscriptionId = stompAccessor.subscriptionId,
            )

            // A guest arriving moves the headcount without touching the named
            // list, so nothing else would say so — and the board they joined
            // would go on reporting the audience it had before they got there.
            announceAudience(gameId)
        }

        // Also outside the authenticated block: the arena chat is public by
        // design -- ChatService does not check membership, because gating it on
        // registration would silence the spectators the arena exists to attract.
        // Counting only signed-in subscribers would report a number nobody in
        // the room recognises.
        if (urlParts != null && areUrlsEqual(destination, TOPIC_TOURNAMENT_CHAT_PATTERN)) {
            gameViewerCountService.join(
                room = GameViewerCountService.tournamentRoom(urlParts[urlParts.size - 2]),
                sessionId = sessionId,
                subscriptionId = stompAccessor.subscriptionId,
            )
        }

        if (event.user != null && urlParts != null) {
            if (areUrlsEqual(destination, TOPIC_GAME_ID_PATTERN)) {
                log.info(
                    "Subscribe to game, session: {}, destination: {}, email: {}",
                    sessionId,
                    destination,
                    event.user!!.name,
                )

                val gameId = urlParts.last()

                try {
                    gameService.publishGameState(gameId)
                } catch (e: GameException) {
                    log.info("Unable to get game state: $e.message")

                    controllerAdvice.handleMessageException(e, stompAccessor, event.message)
                }
            }

            if (areUrlsEqual(destination, TOPIC_PUZZLE_SESSION_PATTERN)) {
                // A puzzle client that joins mid-session would otherwise sit on
                // an empty scoreboard until the next move. The snapshot carries
                // no position — only who is where — so pushing it on subscribe
                // gives a participant their bearings without giving a rival the
                // puzzle.
                val puzzleSessionId = urlParts.last()

                try {
                    puzzleQueryService.publishSessionSnapshot(puzzleSessionId)
                } catch (e: Exception) {
                    log.info("Unable to publish puzzle session snapshot: {}", e.message)
                }
            }

            if (areUrlsEqual(destination, TOPIC_GAME_PRESENCE_PATTERN)) {
                // A client that just reconnected needs to know whether the table
                // is whole again — including whether a grace window is still
                // running against someone — before anything else changes.
                val gameId = urlParts[urlParts.size - 2]

                gamePresenceService.publishSnapshot(gameId)
            }

            if (areUrlsEqual(destination, TOPIC_GAME_SPECTATORS_PATTERN)) {
                log.info(
                    "Subscribe to spectators, session: {}, destination: {}, email: {}",
                    sessionId,
                    destination,
                    event.user!!.name,
                )

                val user = event.user

                if (user is UsernamePasswordAuthenticationToken && user.principal is UserPrincipal) {
                    // /topic/game/{gameId}/spectators -> gameId is the segment before the leaf
                    val gameId = urlParts[urlParts.size - 2]

                    spectatorPresenceService.join(
                        gameId = gameId,
                        sessionId = sessionId,
                        subscriptionId = stompAccessor.subscriptionId,
                        principal = user.principal as UserPrincipal,
                    )
                }
            }

            if (areUrlsEqual(destination, USER_NOTIFICATIONS_PATTERN)) {
                log.info(
                    "Subscribe to notifications, session: {}, destination: {}, email: {}",
                    sessionId,
                    destination,
                    event.user!!.name,
                )

                // /topic/user/{userId}/{channel} -> ["", "topic", "user", userId, channel]
                val userId = urlParts[3].toLong()
                val user = event.user

                if (user is UsernamePasswordAuthenticationToken && user.principal is UserPrincipal) {
                    val userPrincipal = user.principal as UserPrincipal

                    if (userId == userPrincipal.id) {
                        notificationService.sendAllUnread(userPrincipal.id)
                    }
                }
            }

            if (areUrlsEqual(destination, USER_RUNNING_PATTERN)) {
                log.info(
                    "Subscribe to running games, session: {}, destination: {}, email: {}",
                    sessionId,
                    destination,
                    event.user!!.name,
                )

                // /topic/user/{userId}/{channel} -> ["", "topic", "user", userId, channel]
                val userId = urlParts[3].toLong()
                val user = event.user

                if (user is UsernamePasswordAuthenticationToken && user.principal is UserPrincipal) {
                    val userPrincipal = user.principal as UserPrincipal

                    if (userId == userPrincipal.id) {
                        runningGamesService.sendRunningGames(userPrincipal.id)
                    }
                }
            }
        }
    }

    @EventListener
    fun handleWebSocketConnectListener(event: SessionConnectedEvent): String? {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = stompAccessor.sessionId

        if (event.user != null) {
            log.info(
                "Successful socket connection, session: {}, email: {}",
                sessionId,
                event.user!!.name,
            )

            val userId = userIdOf(event.user)

            if (userId != null && sessionId != null) {
                // Only the transition matters: a second tab opening is not a
                // player coming back from a dropped connection.
                if (onlinePresenceService.markOnline(userId, sessionId)) {
                    gamePresenceService.playerCameOnline(userId)
                }
            }
        }

        return sessionId
    }

    @EventListener
    fun handleWebSocketUnsubscribeListener(event: SessionUnsubscribeEvent) {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)

        spectatorPresenceService.leaveSubscription(
            sessionId = stompAccessor.sessionId,
            subscriptionId = stompAccessor.subscriptionId,
        )
        gameViewerCountService
            .leaveSubscription(
                sessionId = stompAccessor.sessionId,
                subscriptionId = stompAccessor.subscriptionId,
            )
            ?.let { gameViewerCountService.gameIdOf(it) }
            ?.let(::announceAudience)
    }

    /**
     * Re-send a board's audience after its headcount changed.
     *
     * Best-effort: a failure here costs a stale number on a panel, and is not a
     * reason to fail a subscribe or leave a socket half-closed.
     */
    private fun announceAudience(gameId: String) {
        try {
            spectatorPresenceService.publishAudience(gameId)
        } catch (e: Exception) {
            log.info("Unable to publish audience for game {}: {}", gameId, e.message)
        }
    }

    @EventListener
    fun handleWebSocketDisconnectListener(event: SessionDisconnectEvent): String? {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = stompAccessor.sessionId

        spectatorPresenceService.leaveSession(sessionId)
        gameViewerCountService
            .leaveSession(sessionId)
            .mapNotNull(gameViewerCountService::gameIdOf)
            .forEach(::announceAudience)

        if (event.user != null) {
            log.info(
                "Connection socket closed, session: {}, email: {}",
                sessionId,
                event.user!!.name,
            )

            val userId = userIdOf(event.user)

            if (userId != null && sessionId != null) {
                // Their last session: only then is the player actually gone from
                // the table, and only then does a grace window start running.
                if (onlinePresenceService.markOffline(userId, sessionId)) {
                    gamePresenceService.playerWentOffline(userId)
                }
            }
        }

        return sessionId
    }

    /** The authenticated user's id behind a STOMP session, or null. */
    private fun userIdOf(user: java.security.Principal?): Long? {
        val principal = (user as? UsernamePasswordAuthenticationToken)?.principal

        return (principal as? UserPrincipal)?.id
    }

    private fun areUrlsEqual(
        destination: String,
        pattern: String,
    ): Boolean {
        val p = Pattern.compile(pattern)
        val matcher = p.matcher(destination)

        return matcher.find()
    }

    companion object {
        private const val TOPIC_GAME_ID_PATTERN = "^/topic/game/[^/]+$"
        private const val TOPIC_PUZZLE_SESSION_PATTERN = "^/topic/puzzle/session/[^/]+$"
        private const val TOPIC_TOURNAMENT_PATTERN = "^/topic/tournament/[^/]+$"
        private const val TOPIC_TOURNAMENT_CHAT_PATTERN = "^/topic/tournament/[^/]+/chat$"
        private const val TOPIC_GAME_SPECTATORS_PATTERN = "^/topic/game/[^/]+/spectators$"
        private const val TOPIC_GAME_PRESENCE_PATTERN = "^/topic/game/[^/]+/presence$"
        private const val USER_NOTIFICATIONS_PATTERN = "^/topic/user/\\d+/notifications$"
        private const val USER_RUNNING_PATTERN = "^/topic/user/\\d+/running$"
    }
}
