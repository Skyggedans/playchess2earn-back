package com.playchess2earn.chess.listener;

import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.service.GameService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class WebSocketEventListener {

    private final String TOPIC_GAME_ID = "/topic/game/%s";
    private final String TOPIC_GAME_ID_PATTERN = "/topic/game/[^/]+$";

    @Autowired
    private GameService gameService;

    @Autowired
    private SimpMessagingTemplate socket;

    @EventListener
    public String handleWebSocketConnectListener(SessionSubscribeEvent event) {
        StompHeaderAccessor stompAccessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = stompAccessor.getSessionId();
        String destination = stompAccessor.getDestination();
        if (event.getUser() != null && destination != null && isMatchUrl(destination, TOPIC_GAME_ID_PATTERN)) {
            log.info("Successful subscribe -> {} destination -> {} email -> {}", sessionId, destination, event.getUser().getName());
            String[] urls = destination.split("/");
            String gameId = urls[urls.length - 1];
            GameDto gameDto = gameService.getGameDto(gameId);
            socket.convertAndSend(String.format(TOPIC_GAME_ID, gameDto.getId()), gameDto);
        }
        return sessionId;
    }

    @EventListener
    public String handleWebSocketConnectListener(SessionConnectedEvent event) {
        StompHeaderAccessor stompAccessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = stompAccessor.getSessionId();
        if (event.getUser() != null) {
            log.info("Successful socket connection -> {} email -> {}", sessionId, event.getUser().getName());
        }
        return sessionId;
    }

    @EventListener
    public String handleWebSocketDisconnectListener(SessionDisconnectEvent event) {
        StompHeaderAccessor stompAccessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = stompAccessor.getSessionId();
        if (event.getUser() != null) {
            log.info("Connection socket closed -> {} email -> {}", sessionId, event.getUser().getName());
        }
        return sessionId;
    }

    private boolean isMatchUrl(String destination, String pattern) {
        Pattern p = Pattern.compile(pattern);
        Matcher matcher = p.matcher(destination);
        return matcher.find();
    }

}
