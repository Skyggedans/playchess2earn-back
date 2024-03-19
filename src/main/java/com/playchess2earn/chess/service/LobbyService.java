package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.LobbyCommissionDto;
import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyGameDto;
import com.playchess2earn.chess.dto.LobbyFilterDto;
import com.playchess2earn.chess.dto.LobbyResponseDto;
import com.playchess2earn.chess.entity.User;
import org.springframework.data.domain.Pageable;

public interface LobbyService {

    LobbyResponseDto getGames(User user, Pageable pageable, LobbyFilterDto filter);

    LobbyGameDto getGame(String id);

    LobbyGameDto createGame(User user, LobbyCreateDto createDto);

    LobbyGameDto acceptGame(User user, String id);

    LobbyGameDto setCommission(User user, LobbyCommissionDto priorityDto);

    void cancelGame(User user, String id);

    void cancelAllChallenges(User user);

}
