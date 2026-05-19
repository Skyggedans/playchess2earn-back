package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameMoveDto
import org.mapstruct.Mapper
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy


@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
interface GameMoveMapper {
    fun mapToStompDto(gameMove: GameMove): StompGameMoveDto
    fun mapToEntity(dto: StompGameMoveDto): GameMove
}