package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.dto.GameInteractionDto;
import com.playchess2earn.chess.dto.GameMoveDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.entity.Lobby;
import com.playchess2earn.chess.entity.User;

import org.springframework.security.core.Authentication;

import java.util.List;

public interface GameService {

    List<Game> findAllStartedGame();

    GameDto getGame(String gameId);

    void create(Lobby lobby);

    GameDto update(Game game);

    void move(String gameId, GameMoveDto gameMoveDto, Authentication authentication);

    void interaction(Authentication authentication, String gameId, GameInteractionDto gameInteractionDto);

    void timeIsOver(Game game, long currentTime);

    void rematch(GameInteractionDto interaction, User user, Game game);

}
