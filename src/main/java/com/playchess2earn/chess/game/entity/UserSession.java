package com.playchess2earn.chess.game.entity;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
public class UserSession {

    protected volatile static Map<String, WebSocketSession> sessionsMap = new ConcurrentHashMap<>();

    public synchronized void addSession(String username, WebSocketSession session) {
        session.getAttributes().put("username", username);
        sessionsMap.put(username, session);
    }

    public synchronized void removeSession(String username) {
        sessionsMap.remove(username);
    }

    public synchronized void sendMessage(String fromUsername, String toUsername, String message) {
        if (fromUsername.equals(toUsername)) {
            return;
        }

        WebSocketSession webSocketSession = sessionsMap.get(toUsername);
        TextMessage textMessage = new TextMessage(message);

        try {
            webSocketSession.sendMessage(textMessage);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

}
