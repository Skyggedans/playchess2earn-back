package com.playchess2earn.chess.game.handler;

import com.playchess2earn.chess.dto.gaming.GameMessageDto;
import com.playchess2earn.chess.game.GameContextAdapter;
import org.springframework.web.socket.WebSocketSession;

public interface GameMessagesHandler {

    void reactToMessages(WebSocketSession session, GameMessageDto messageDto, GameContextAdapter gamingCtxAdapter);

}
