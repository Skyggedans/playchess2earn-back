package com.playchess2earn.chess.listener;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

@Slf4j
@Component
public class WebSocketEventListener {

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

}
