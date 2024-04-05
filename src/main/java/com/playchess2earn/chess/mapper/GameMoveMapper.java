package com.playchess2earn.chess.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import com.playchess2earn.chess.dto.stomp.StompGameMoveDto;
import com.playchess2earn.chess.entity.GameMove;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.IGNORE
)
public interface GameMoveMapper {

    StompGameMoveDto mapToStompDto(GameMove gameMove);

    GameMove mapToEntity(StompGameMoveDto dto);

}
