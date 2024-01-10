package com.playchess2earn.chess.mapper;

import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.entity.Lobby;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import java.util.List;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.IGNORE,
        uses = UserMapper.class
)
public interface LobbyMapper {

    Lobby mapToEntity(LobbyCreateDto createDto);

    LobbyDto mapToDto(Lobby lobby);

    List<LobbyDto> mapToDto(List<Lobby> lobby);

}
