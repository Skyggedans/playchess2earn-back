package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.dto.LobbyPriorityDto;
import com.playchess2earn.chess.dto.LobbyUpdateDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.LobbyStatus;

import java.util.List;

public interface LobbyService {

    List<LobbyDto> getLobbies(LobbyStatus status);

    LobbyDto getLobby(Long id);

    LobbyDto create(User user, LobbyCreateDto createDto);

    LobbyDto update(User user, LobbyUpdateDto updateDto);

    LobbyDto updatePriority(User user, LobbyPriorityDto priorityDto);

    void cancel(User user);

}
