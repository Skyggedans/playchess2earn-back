package com.playchess2earn.chess.mapper;

import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.entity.Game;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.IGNORE
)
public interface GameMapper {

    GameDto mapToDto(Game game);

    Game mapToGame(GameDto dto);

}
