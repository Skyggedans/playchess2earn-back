package com.playchess2earn.chess.mapper;

import java.util.List;

import org.mapstruct.AfterMapping;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.MappingTarget;
import org.mapstruct.ReportingPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;

import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyFilterDto;
import com.playchess2earn.chess.dto.LobbyGameDto;
import com.playchess2earn.chess.dto.stomp.StompLobbyGameDto;
import com.playchess2earn.chess.entity.LobbyGame;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE, uses = UserMapper.class)
public abstract class LobbyMapper {

    @Autowired
    private SimpUserRegistry registry;

    public abstract LobbyGameDto mapToDto(LobbyGame lobby);

    public abstract StompLobbyGameDto mapToStompDto(LobbyGameDto lobbyDto);

    public abstract StompLobbyGameDto mapToStompDto(LobbyGame lobby);

    public abstract LobbyFilterDto mapToFilter(LobbyGameDto lobbyDto);

    public abstract List<LobbyGameDto> mapToDtos(List<LobbyGame> lobby);

    public abstract LobbyGame mapToEntity(LobbyCreateDto createDto);

    @AfterMapping
    public void checkOnlinePlayers(LobbyGame lobby, @MappingTarget LobbyGameDto lobbyDto) {
        SimpUser whiteUser = null;
        SimpUser blackUser = null;

        if (lobby.getWhitePlayer() != null) {
            whiteUser = registry.getUser(lobby.getWhitePlayer().getEmail());
        }

        if (lobby.getBlackPlayer() != null) {
            blackUser = registry.getUser(lobby.getBlackPlayer().getEmail());
        }

        lobbyDto.setWhitePlayerOnline(whiteUser != null);
        lobbyDto.setBlackPlayerOnline(blackUser != null);
    }

}
