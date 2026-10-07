package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.game.GameException
import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.RunningGamesService
import com.playchess2earn.chess.notification.NotificationService
import com.playchess2earn.chess.puzzle.PuzzleQueryService
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.messaging.simp.SimpAttributesContextHolder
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
    private val gamePresenceService: GamePresenceService,
    private val sessionPresence: SessionPresence,
    private val puzzleQueryService: PuzzleQueryService,
    private val tournamentQueryService: TournamentQueryService,
    private val subscriptionReplies: SubscriptionReplies,
    private val revokedSockets: RevokedSockets,
) {
    private val log = LoggerFactory.getLogger(WebSocketEventListener::class.java)

    /**
     * Answers a SUBSCRIBE with the state of what it subscribed to.
     *
     * Every answer goes to this subscription alone ([SubscriptionReplies],
     * EG-536): the subscriber needs it, the rest of the room already has it.
     * Published to the topic, it sent each player and spectator a full frame
     * whenever anybody opened the board or reconnected, a guest included.
     */
    @EventListener
    @Async("subscribeExecutor")
    fun handleWebSocketConnectListener(event: SessionSubscribeEvent) {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = stompAccessor.sessionId ?: return
        val subscriptionId = stompAccessor.subscriptionId ?: return
        val destination = stompAccessor.destination ?: return
        val urlParts = destination.split("/")

        fun reply(payload: Any) = subscriptionReplies.send(sessionId, subscriptionId, destination, payload)

        // Deliberately outside the authenticated block below: the arena
        // scoreboard is public, so a guest watching a running tournament needs
        // its bearings too, and would otherwise sit on an empty board until the
        // next score change.
        if (areUrlsEqual(destination, TOPIC_TOURNAMENT_PATTERN)) {
            try {
                tournamentQueryService.snapshotOf(urlParts.last())?.let(::reply)
            } catch (e: Exception) {
                log.info("Unable to send tournament snapshot: {}", e.message)
            }
        }

        // Also outside the authenticated block, and for the same reason:
        // watching is public, so a signed-out visitor is a viewer like any
        // other, and the arena chat is public by design -- ChatService does
        // not check membership, because gating it on registration would
        // silence the spectators the arena exists to attract. The headcount
        // counts them; the named spectator list still only sees accounts.
        // Both under the session's lock (EG-504): a subscribe handled after
        // its own close must not count anybody.
        if (areUrlsEqual(destination, TOPIC_GAME_SPECTATORS_PATTERN) ||
            areUrlsEqual(destination, TOPIC_TOURNAMENT_CHAT_PATTERN)
        ) {
            sessionPresence.joinAudience(sessionId, subscriptionId, destination)
        }

        if (event.user != null) {
            if (areUrlsEqual(destination, TOPIC_GAME_ID_PATTERN)) {
                log.info(
                    "Subscribe to game, session: {}, destination: {}, email: {}",
                    sessionId,
                    destination,
                    event.user!!.name,
                )

                val gameId = urlParts.last()

                try {
                    reply(gameService.snapshotOf(gameId))
                } catch (e: GameException) {
                    log.info("Unable to get game state: $e.message")

                    controllerAdvice.handleMessageException(e, stompAccessor, event.message)
                }
            }

            if (areUrlsEqual(destination, TOPIC_PUZZLE_SESSION_PATTERN)) {
                // A puzzle client that joins mid-session would otherwise sit on
                // an empty scoreboard until the next move. The snapshot carries
                // no position — only who is where — so it gives a participant
                // their bearings without giving a rival the puzzle.
                val puzzleSessionId = urlParts.last()

                try {
                    puzzleQueryService.sessionSnapshot(puzzleSessionId)?.let(::reply)
                } catch (e: Exception) {
                    log.info("Unable to send puzzle session snapshot: {}", e.message)
                }
            }

            if (areUrlsEqual(destination, TOPIC_GAME_PRESENCE_PATTERN)) {
                // A client that just reconnected needs to know whether the table
                // is whole again — including whether a grace window is still
                // running against someone — before anything else changes.
                val gameId = urlParts[urlParts.size - 2]

                reply(gamePresenceService.snapshot(gameId))
            }

            if (areUrlsEqual(destination, TOPIC_GAME_SPECTATORS_PATTERN)) {
                log.info(
                    "Subscribe to spectators, session: {}, destination: {}, email: {}",
                    sessionId,
                    destination,
                    event.user!!.name,
                )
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
                        reply(notificationService.getAllUnread(userPrincipal.id))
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
                        reply(runningGamesService.getRunningGames(userPrincipal.id))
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
        }

        // Every session, a guest's too: whatever presence it gets later, its
        // replica must be able to find it (EG-504). With the auth session its
        // token named, which Spring hands this event in the attributes the
        // handshake left, so that a revoke can find its socket (EG-537).
        if (sessionId != null) {
            val handshake = SimpAttributesContextHolder.getAttributes()

            sessionPresence.connected(
                sessionId,
                principalOf(event.user),
                handshake?.getAttribute(WebSocketHandshakeHandler.AUTH_SESSION_ATTRIBUTE) as? String,
            )

            // Revoked before the handshake: a guest's socket, which its client
            // would reopen with the same token every few seconds, refused its
            // own topics each time. Told now, it signs out instead.
            if (handshake?.getAttribute(WebSocketHandshakeHandler.AUTH_SESSION_REVOKED_ATTRIBUTE) == true) {
                revokedSockets.close(sessionId)
            }
        }

        return sessionId
    }

    @EventListener
    fun handleWebSocketUnsubscribeListener(event: SessionUnsubscribeEvent) {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = stompAccessor.sessionId ?: return
        val subscriptionId = stompAccessor.subscriptionId ?: return

        sessionPresence.leftAudience(sessionId, subscriptionId)
    }

    @EventListener
    fun handleWebSocketDisconnectListener(event: SessionDisconnectEvent): String? {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = stompAccessor.sessionId

        if (event.user != null) {
            log.info(
                "Connection socket closed, session: {}, email: {}",
                sessionId,
                event.user!!.name,
            )
        }

        // The audience, the player's presence and the grace windows, closed
        // the way the sweep closes a dead replica's sessions (EG-504).
        if (sessionId != null) {
            sessionPresence.disconnected(sessionId)
        }

        return sessionId
    }

    /** The authenticated user behind a STOMP session, or null for a guest. */
    private fun principalOf(user: java.security.Principal?): UserPrincipal? =
        (user as? UsernamePasswordAuthenticationToken)?.principal as? UserPrincipal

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
