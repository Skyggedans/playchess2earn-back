package com.playchess2earn.chess.service;

import java.util.List;

import org.springframework.security.core.Authentication;

import com.github.bhlangonijr.chesslib.Side;
import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.dto.GameInteractionDto;
import com.playchess2earn.chess.dto.GameMoveDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.entity.GameTimers;
import com.playchess2earn.chess.entity.LobbyGame;
import com.playchess2earn.chess.entity.User;

public interface GameService {

    void checkGameTimers(String gameId);

    void createGame(LobbyGame lobby);

    Game getGame(String gameId);

    GameDto getGameDto(String gameId);

    GameTimers getGameTimers(String gameId, Side side, Long expiration);

    List<GameDto> getAllRunningGames();

    void interaction(Authentication authentication, String gameId, GameInteractionDto gameInteractionDto);

    void move(Authentication authentication, String gameId, GameMoveDto gameMoveDto);

    void rematch(GameInteractionDto interaction, User user, Game game);

    GameDto saveGameAndMemoGameDto(Game game);

    void sendFullGameState(String gameId);

}
