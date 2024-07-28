package com.playchess2earn.chess.listener

import com.playchess2earn.chess.security.UserPrincipal
import com.playchess2earn.chess.service.GameService
import com.playchess2earn.chess.service.LobbyService
import com.playchess2earn.chess.service.NotificationService
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.web.socket.messaging.SessionConnectedEvent
import org.springframework.web.socket.messaging.SessionDisconnectEvent
import org.springframework.web.socket.messaging.SessionSubscribeEvent
import java.util.regex.Pattern

@Component
class WebSocketEventListener(
    private val gameService: GameService,
    private val lobbyService: LobbyService,
    private val notificationService: NotificationService,
) {
    private val log = LoggerFactory.getLogger(WebSocketEventListener::class.java)

    @EventListener
    fun handleWebSocketConnectListener(event: SessionSubscribeEvent): String? {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = stompAccessor.sessionId
        val destination = stompAccessor.destination

        if (event.user != null && destination != null) {
            if (areUrlsEqual(destination, TOPIC_GAME_ID_PATTERN)) {
                log.info(
                    "Subscribe to game, session: {}, destination: {}, email: {}",
                    sessionId,
                    destination,
                    event.user!!.name
                )

                val urlParts = destination.split("/")
                val gameId = urlParts.last()
                val lobbyGameDto = lobbyService.getGame(gameId)

                gameService.sendGameState(lobbyGameDto)
            }

            if (areUrlsEqual(destination, TOPIC_NOTIFICATIONS_PATTERN)) {
                log.info(
                    "Subscribe to notifications, session: {}, destination: {}, email: {}",
                    sessionId,
                    destination,
                    event.user!!.name
                )

                val urlParts = destination.split("/")
                val userId = urlParts.last().toLong()
                val user = event.user

                if (user is UsernamePasswordAuthenticationToken && user.principal is UserPrincipal) {
                    val userPrincipal = user.principal as UserPrincipal

                    if (userId == userPrincipal.id) {
                        notificationService.sendAllUnread(userPrincipal.id)
                    }
                }
            }

            if (areUrlsEqual(destination, TOPIC_RUNNING_PATTERN)) {
                log.info(
                    "Subscribe to running games, session: {}, destination: {}, email: {}",
                    sessionId,
                    destination,
                    event.user!!.name
                )

                val urlParts = destination.split("/")
                val userId = urlParts.last().toLong()
                val user = event.user

                if (user is UsernamePasswordAuthenticationToken && user.principal is UserPrincipal) {
                    val userPrincipal = user.principal as UserPrincipal

                    if (userId == userPrincipal.id) {
                        gameService.sendRunningGames(userPrincipal.id)
                    }
                }
            }
        }

        return sessionId
    }

    @EventListener
    fun handleWebSocketConnectListener(event: SessionConnectedEvent): String? {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = stompAccessor.sessionId

        if (event.user != null) {
            log.info("Successful socket connection, session: {}, email: {}", sessionId, event.user!!.name)
        }

        return sessionId
    }

    @EventListener
    fun handleWebSocketDisconnectListener(event: SessionDisconnectEvent): String? {
        val stompAccessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = stompAccessor.sessionId

        if (event.user != null) {
            log.info("Connection socket closed, session: {}, email: {}", sessionId, event.user!!.name)
        }

        return sessionId
    }

    private fun areUrlsEqual(destination: String, pattern: String): Boolean {
        val p = Pattern.compile(pattern)
        val matcher = p.matcher(destination)

        return matcher.find()
    }

    companion object {
        private const val TOPIC_GAME_ID_PATTERN = "/topic/game/[^/]+$"
        private const val TOPIC_NOTIFICATIONS_PATTERN = "/topic/notifications/[^/]+$"
        private const val TOPIC_RUNNING_PATTERN = "/topic/running/[^/]+$"
    }
}