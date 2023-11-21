package com.playchess2earn.chess.game.handler;

import com.playchess2earn.chess.dto.gaming.GameDto;
import com.playchess2earn.chess.dto.gaming.GameMessageDto;
import com.playchess2earn.chess.game.GameContextAdapter;
import com.playchess2earn.chess.game.entity.GameRoom;
import com.playchess2earn.chess.game.entity.UserSession;
import com.playchess2earn.chess.util.SessionUtil;
import org.springframework.web.socket.WebSocketSession;

public class UserConnectedHandler implements GameMessagesHandler {

    @Override
    public synchronized void reactToMessages(WebSocketSession session,
                                             GameMessageDto messageDto,
                                             GameContextAdapter gamingCtxAdapter) {
        UserSession userSession = gamingCtxAdapter.getUserSession();
        GameRoom gameRoom = gamingCtxAdapter.getGameRoom();
        String fromUsername = session.getAttributes().get("username").toString();
        String roomId = SessionUtil.getRoomId(session);
        GameDto game = gameRoom.getGame(roomId);
        game.getConnectedUsers().forEach(username ->
                userSession.sendMessage(fromUsername, username, fromUsername + " connected."));
    }

}
