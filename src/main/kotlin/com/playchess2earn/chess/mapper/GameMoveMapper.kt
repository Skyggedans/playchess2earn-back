package com.playchess2earn.chess.mapper

import com.playchess2earn.chess.dto.stomp.StompGameMoveDto
import com.playchess2earn.chess.entity.GameMove
import org.mapstruct.Mapper
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
interface GameMoveMapper {
    fun mapToStompDto(gameMove: GameMove): StompGameMoveDto
    fun mapToEntity(dto: StompGameMoveDto): GameMove
}