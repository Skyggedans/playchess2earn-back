package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.shared.chess.positionEvaluationDto
import org.mapstruct.AfterMapping
import org.mapstruct.Mapper
import org.mapstruct.MappingTarget
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy


@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
abstract class GameMoveMapper {
    abstract fun mapToStompDto(gameMove: GameMove): StompGameMoveDto
    abstract fun mapToEntity(dto: StompGameMoveDto): GameMove

    @AfterMapping
    fun mapEvaluation(gameMove: GameMove, @MappingTarget dto: StompGameMoveDto): StompGameMoveDto =
        dto.copy(
            evaluation = positionEvaluationDto(
                cp = gameMove.evaluationCp,
                mate = gameMove.evaluationMate,
                depth = gameMove.evaluationDepth,
                bestMove = gameMove.evaluationBestMove,
                engine = gameMove.evaluationEngine,
            )
        )
}
