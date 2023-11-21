package com.playchess2earn.chess.game;

import com.playchess2earn.chess.game.entity.GameRoom;
import com.playchess2earn.chess.game.entity.UserSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class GameContextAdapter {

    @Autowired
    private UserSession userSession;

    @Autowired
    private GameRoom gameRoom;

    public UserSession getUserSession() {
        return userSession;
    }

    public GameRoom getGameRoom() {
        return gameRoom;
    }

}
