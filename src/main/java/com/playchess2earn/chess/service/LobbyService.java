package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.LobbyCommissionDto;
import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.LobbyStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface LobbyService {

    Page<LobbyDto> getLobbies(User user, Pageable pageable, LobbyStatus status, String owner);

    LobbyDto getLobby(String id);

    LobbyDto create(User user, LobbyCreateDto createDto);

    LobbyDto acceptLobby(User user, String id);

    LobbyDto setCommission(User user, LobbyCommissionDto priorityDto);

    void cancel(User user, String id);

    void cancelAllChallenge(User user);

}
