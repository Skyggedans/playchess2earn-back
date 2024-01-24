package com.playchess2earn.chess.mapper;

import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.dto.GameShortDto;
import com.playchess2earn.chess.entity.Game;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.IGNORE,
        uses = LobbyMapper.class
)
public interface GameMapper {

    @Mapping(source = "lobby", target = "lobby", qualifiedByName = "checkOnlinePlayers")
    GameDto mapToDto(Game game);

    Game mapToGame(GameDto dto);

    GameShortDto mapToShort(GameDto dto);

}
