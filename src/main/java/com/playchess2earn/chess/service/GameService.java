package com.playchess2earn.chess.service;

import java.util.List;

import org.springframework.security.core.Authentication;

import com.github.bhlangonijr.chesslib.Side;
import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.dto.GameInteractionDto;
import com.playchess2earn.chess.dto.GameMoveDto;
import com.playchess2earn.chess.dto.GameShortDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.entity.GameTimers;
import com.playchess2earn.chess.entity.LobbyGame;
import com.playchess2earn.chess.entity.User;

public interface GameService {

    void checkGameTimers(String gameId);

    void createGame(LobbyGame lobby);

    Game getGame(String gameId);

    GameDto getGameDto(String gameId);

    GameTimers getGameTimers(String gameId, Side side, long expiration);

    List<GameDto> getRunningGames(long userId);

    void interaction(Authentication authentication, String gameId, GameInteractionDto gameInteractionDto);

    void move(Authentication authentication, String gameId, GameMoveDto gameMoveDto);

    void rematch(GameInteractionDto interaction, User user, Game game);

    GameDto saveGameAndMemoGameDto(Game game);

    void sendShortGameState(GameShortDto gameDto);
    
    void sendFullGameState(GameDto gameDto);

    void sendRunningGames(long userId, List<GameDto> runningGames);

    List<GameDto> updateUsersRunningGamesCache(long userId, Game game);

}
