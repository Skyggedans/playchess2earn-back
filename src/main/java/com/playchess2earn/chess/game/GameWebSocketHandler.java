package com.playchess2earn.chess.game;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.playchess2earn.chess.dto.gaming.GameDto;
import com.playchess2earn.chess.dto.gaming.GameMessageDto;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.game.entity.GameRoom;
import com.playchess2earn.chess.game.entity.UserSession;
import com.playchess2earn.chess.util.SessionUtil;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import static org.springframework.web.socket.CloseStatus.SERVER_ERROR;

@Component
@RequiredArgsConstructor
public class GameWebSocketHandler extends TextWebSocketHandler {

    @Autowired
    private UserSession userSession;

    @Autowired
    private GameRoom gameRoom;

    @Autowired
    private GameMessageSendingHandler gameMessageHandler;

    @Autowired
    private ObjectMapper objectMapper;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        var principal = session.getPrincipal();

        if (principal == null || principal.getName() == null) {
            session.close(SERVER_ERROR.withReason("User must be authenticated"));
            return;
        }

        String roomId = SessionUtil.getRoomId(session);
        String connectedUsername = principal.getName();

        userSession.addSession(connectedUsername, session);
        gameRoom.addUserToRoom(roomId, connectedUsername);
    }

    @SneakyThrows
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        if (message.getPayload().isEmpty()) {
            return;
        }
        GameMessageDto gameMessage = objectMapper.readValue(message.getPayload(), GameMessageDto.class);
        gameMessageHandler.processMessage(session, gameMessage);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String roomId = SessionUtil.getRoomId(session);
        String connectedUser = session.getAttributes().get("username").toString();

        GameDto gameDto = gameRoom.getGame(roomId);
        gameDto.getConnectedUsers().remove(connectedUser);

        userSession.removeSession(connectedUser);
        gameRoom.removeGame(gameDto);
    }

}
