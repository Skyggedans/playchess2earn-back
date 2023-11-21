package com.playchess2earn.chess.game.entity;

import com.playchess2earn.chess.dto.gaming.GameDto;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class GameRoom {

    protected volatile static Map<String, GameDto> gameRoomsMap = new ConcurrentHashMap<>();

    public synchronized void addUserToRoom(String roomId, String connectUser) {
        GameDto gameDto;
        if (gameRoomsMap.containsKey(roomId)) {
            gameDto = gameRoomsMap.get(roomId);
            gameDto.getConnectedUsers().add(connectUser);
        } else {
            List<String> connectedUsers = new ArrayList<>();
            connectedUsers.add(connectUser);

            gameDto = new GameDto();
            gameDto.setId(roomId);
            gameDto.setConnectedUsers(connectedUsers);
        }
        gameRoomsMap.put(roomId, gameDto);
    }

    public synchronized GameDto getGame(String roomId) {
        return gameRoomsMap.get(roomId);
    }

    public synchronized void removeGame(GameDto gameDto) {
        if (gameDto.getConnectedUsers().isEmpty()) {
            gameRoomsMap.remove(gameDto.getId());
        }
    }

}
