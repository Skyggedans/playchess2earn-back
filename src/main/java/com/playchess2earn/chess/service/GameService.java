package com.playchess2earn.chess.service;

import java.util.List;

import org.springframework.security.core.Authentication;

import com.playchess2earn.chess.dto.stomp.StompGameDto;
import com.playchess2earn.chess.dto.stomp.StompGameInteractionDto;
import com.playchess2earn.chess.dto.stomp.StompGameMoveDto;
import com.playchess2earn.chess.dto.stomp.StompGameShortDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.entity.GameTimers;
import com.playchess2earn.chess.entity.LobbyGame;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.GameSide;

public interface GameService {
    void checkGameTimers(String gameId);

    void createGame(LobbyGame lobby);

    Game getGame(String gameId);

    StompGameDto getGameDto(String gameId);

    GameTimers getGameTimers(String gameId, GameSide side, long expiration);

    List<StompGameDto> getRunningGames(long userId);

    void processInteraction(Authentication authentication, String gameId, StompGameInteractionDto gameInteractionDto);

    void move(Authentication authentication, String gameId, StompGameMoveDto gameMoveDto);

    void rematch(StompGameInteractionDto interaction, User user, Game game);

    StompGameDto saveGameAndMemoGameDto(Game game);

    void sendGameState(StompGameShortDto gameDto);

    void sendRunningGames(long userId);

    void sendRunningGames(long userId, List<StompGameDto> runningGames);

    List<StompGameDto> updateUsersRunningGamesCache(long userId, Game game);
}
