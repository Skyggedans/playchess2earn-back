package com.playchess2earn.chess.mapper

import com.playchess2earn.chess.dto.stomp.StompGameDto
import com.playchess2earn.chess.dto.stomp.StompGameShortDto
import com.playchess2earn.chess.entity.Game
import com.playchess2earn.chess.enums.GameSide
import com.playchess2earn.chess.enums.GameTimeLimit
import org.mapstruct.*

@Mapper(
    componentModel = MappingConstants.ComponentModel.SPRING,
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