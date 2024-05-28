package com.playchess2earn.chess.listener;

import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import com.playchess2earn.chess.security.UserPrincipal;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.NotificationService;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
public class WebSocketEventListener {

    private final String TOPIC_GAME_ID_PATTERN = "/topic/game/[^/]+$";
    private final String TOPIC_NOTIFICATIONS_PATTERN = "/topic/notifications/[^/]+$";
    private final String TOPIC_RUNNING_PATTERN = "/topic/running/[^/]+$";

    @Autowired
    private GameService gameService;

    @Autowired
    private NotificationService notificationService;

    @EventListener
    public String handleWebSocketConnectListener(SessionSubscribeEvent event) {
        final var stompAccessor = StompHeaderAccessor.wrap(event.getMessage());
        final var sessionId = stompAccessor.getSessionId();
        final var destination = stompAccessor.getDestination();

        if (event.getUser() != null && destination != null) {
            if (areUrlsEqual(destination, TOPIC_GAME_ID_PATTERN)) {
                log.info("Subscribe to game, session: {}, destination: {}, email: {}", sessionId, destination,
                        event.getUser().getName());

                final var urlParts = destination.split("/");
                final var gameId = urlParts[urlParts.length - 1];

                gameService.sendGameState(gameService.getGameDto(gameId));
            }

            if (areUrlsEqual(destination, TOPIC_NOTIFICATIONS_PATTERN)) {
                log.info("Subscribe to notifications, session: {}, destination: {}, email: {}", sessionId, destination,
                        event.getUser().getName());

                final var urlParts = destination.split("/");
                final Long userId = Long.parseLong(urlParts[urlParts.length - 1]);

                if (event.getUser() instanceof UsernamePasswordAuthenticationToken userToken
                        && userToken.getPrincipal() instanceof UserPrincipal userPrincipal
                        && userId.equals(userPrincipal.getId())) {
                    notificationService.sendAllUnread(userPrincipal.getId());
                }
            }

            if (areUrlsEqual(destination, TOPIC_RUNNING_PATTERN)) {
                log.info("Subscribe to running games, session: {}, destination: {}, email: {}", sessionId, destination,
                        event.getUser().getName());

                final var urlParts = destination.split("/");    
                final Long userId = Long.parseLong(urlParts[urlParts.length - 1]);

                if (event.getUser() instanceof UsernamePasswordAuthenticationToken userToken
                        && userToken.getPrincipal() instanceof UserPrincipal userPrincipal
                        && userId.equals(userPrincipal.getId())) {
                    gameService.sendRunningGames(userPrincipal.getId());
                }
            }
        }

        return sessionId;
    }

    @EventListener
    public String handleWebSocketConnectListener(SessionConnectedEvent event) {
        final var stompAccessor = StompHeaderAccessor.wrap(event.getMessage());
        final var sessionId = stompAccessor.getSessionId();

        if (event.getUser() != null) {
            log.info("Successful socket connection, session: {}, email: {}", sessionId, event.getUser().getName());
        }

        return sessionId;
    }

    @EventListener
    public String handleWebSocketDisconnectListener(SessionDisconnectEvent event) {
        final var stompAccessor = StompHeaderAccessor.wrap(event.getMessage());
        final var sessionId = stompAccessor.getSessionId();

        if (event.getUser() != null) {
            log.info("Connection socket closed, session: {}, email: {}", sessionId, event.getUser().getName());
        }

        return sessionId;
    }

    private boolean areUrlsEqual(String destination, String pattern) {
        final var p = Pattern.compile(pattern);
        final var matcher = p.matcher(destination);

        return matcher.find();
    }

}
