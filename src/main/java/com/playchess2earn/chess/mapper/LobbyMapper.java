package com.playchess2earn.chess.mapper;

import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.dto.LobbyFilterDto;
import com.playchess2earn.chess.entity.Lobby;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;

import java.util.List;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.IGNORE,
        uses = UserMapper.class
)
public abstract class LobbyMapper {

    @Autowired
    private SimpUserRegistry registry;

    public abstract Lobby mapToEntity(LobbyCreateDto createDto);

    public abstract LobbyDto mapToDto(Lobby lobby);

    public abstract LobbyFilterDto mapToFilter(LobbyDto lobbyDto);

    public abstract List<LobbyDto> mapToDto(List<Lobby> lobby);

    @Named("checkOnlinePlayers")
    public LobbyDto checkOnlinePlayers(Lobby lobby) {
        LobbyDto lobbyDto = mapToDto(lobby);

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
        return lobbyDto;
    }

}
