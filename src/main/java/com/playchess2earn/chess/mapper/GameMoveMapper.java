package com.playchess2earn.chess.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import com.playchess2earn.chess.dto.GameMoveDto;
import com.playchess2earn.chess.entity.GameMove;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.IGNORE
)
public interface GameMoveMapper {

    GameMoveDto mapToDto(GameMove gameMove);

    GameMove mapToGameMove(GameMoveDto dto);

}
