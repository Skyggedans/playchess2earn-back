package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.shared.chess.positionEvaluationDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyMapper
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import org.mapstruct.*


@Mapper(
    componentModel = MappingConstants.ComponentModel.SPRING,
    injectionStrategy = InjectionStrategy.CONSTRUCTOR,
    unmappedTargetPolicy = ReportingPolicy.IGNORE,
    uses = [LobbyMapper::class, GameMoveMapper::class]
)
abstract class GameMapper {
    @Mapping(target = "whitePlayerTime", ignore = true)
    @Mapping(target = "blackPlayerTime", ignore = true)
    abstract fun mapToStompDto(game: Game): StompGameDto

    abstract fun mapToStompShortDto(dto: StompGameDto): StompGameShortDto
    abstract fun mapToEntity(dto: StompGameDto): Game

    @AfterMapping
    fun calculateRemainingTimes(game: Game, @MappingTarget dto: StompGameDto): StompGameDto {
        return dto
            .copy(
                evaluation = positionEvaluationDto(
                    cp = game.evaluationCp,
                    mate = game.evaluationMate,
                    depth = game.evaluationDepth,
                    bestMove = game.evaluationBestMove,
                    engine = game.evaluationEngine,
                ),
                whitePlayerTime = game.whitePlayerTime,
                blackPlayerTime = game.blackPlayerTime
            )
            .let {
                if (game.timeLimit == GameTimeLimit.LIMITED && game.status.isInProgress && game.moves.size > 1) {
                    val currentTime = System.currentTimeMillis()

                    game.lastMove?.let { lastMove ->
                        val difference = (currentTime - lastMove.time.toInt()).toInt()

                        when (game.currentSide) {
                            GameSide.WHITE ->
                                if (game.whitePlayerTime > difference) {
                                    it.copy(
                                        whitePlayerTime = game.whitePlayerTime - difference
                                    )
                                } else {
                                    it
                                }

                            GameSide.BLACK ->
                                if (game.blackPlayerTime > difference) {
                                    it.copy(
                                        blackPlayerTime = game.blackPlayerTime - difference
                                    )
                                } else {
                                    it
                                }

                            else -> it
                        }
                    } ?: it
                } else {
                    it
                }
            }
    }
}
