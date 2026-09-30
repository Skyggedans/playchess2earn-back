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

    /**
     * What the constructor mapping leaves out: the evaluation, and `isDrop`,
     * which MapStruct does not see — a Kotlin `is` getter on a boxed Boolean
     * is no property to it, and every drop went out without its `d`. Both
     * here, in the one after-mapping: a second one would be generated and
     * never called.
     */
    @AfterMapping
    fun mapEvaluationAndDrop(
        gameMove: GameMove,
        @MappingTarget dto: StompGameMoveDto,
    ): StompGameMoveDto =
        dto.copy(
            isDrop = gameMove.isDrop,
            evaluation = positionEvaluationDto(
                cp = gameMove.evaluationCp,
                mate = gameMove.evaluationMate,
                depth = gameMove.evaluationDepth,
                bestMove = gameMove.evaluationBestMove,
                engine = gameMove.evaluationEngine,
            )
        )
}
