package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.LobbyCommissionDto;
import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.dto.LobbyFilterDto;
import com.playchess2earn.chess.dto.LobbyResponseDto;
import com.playchess2earn.chess.entity.User;
import org.springframework.data.domain.Pageable;

public interface LobbyService {

    LobbyResponseDto getLobbies(User user, Pageable pageable, LobbyFilterDto filter);

    LobbyDto getLobby(String id);

    LobbyDto create(User user, LobbyCreateDto createDto);

    LobbyDto acceptLobby(User user, String id);

    LobbyDto setCommission(User user, LobbyCommissionDto priorityDto);

    void cancel(User user, String id);

    void cancelAllChallenge(User user);

}
