package com.playchess2earn.chess.game.handler;

import com.playchess2earn.chess.constants.GameMessageType;

import java.util.HashMap;
import java.util.Map;

public class GameMessageHandlerFactory {

    private final static Map<String, GameMessagesHandler> messageTypeToHandlerMap = new HashMap<>();

    static {
        messageTypeToHandlerMap.put(GameMessageType.USER_CONNECT, new UserConnectedHandler());
    }

    public GameMessagesHandler createMessageHandler(String gameMessageType) {
        return messageTypeToHandlerMap.get(gameMessageType);
    }

}
