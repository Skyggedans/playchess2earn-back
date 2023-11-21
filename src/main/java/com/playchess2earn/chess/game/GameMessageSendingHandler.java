package com.playchess2earn.chess.game;

import com.playchess2earn.chess.dto.gaming.GameMessageDto;
import com.playchess2earn.chess.game.handler.GameMessageHandlerFactory;
import com.playchess2earn.chess.game.handler.GameMessagesHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.WebSocketSession;

@Service
public class GameMessageSendingHandler {

    @Autowired
    private GameContextAdapter gameContextAdapter;

    public synchronized void processMessage(WebSocketSession session, GameMessageDto messageDto) {
        GameMessageHandlerFactory gameMessageHandlerFactory = new GameMessageHandlerFactory();
        GameMessagesHandler messageHandler = gameMessageHandlerFactory.createMessageHandler(messageDto.getType());

        messageHandler.reactToMessages(session, messageDto, gameContextAdapter);
    }

}
