package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyMapper
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.positionEvaluationDto
import org.mapstruct.*
import org.springframework.beans.factory.annotation.Autowired

@Mapper(
    componentModel = MappingConstants.ComponentModel.SPRING,
    injectionStrategy = InjectionStrategy.CONSTRUCTOR,
    unmappedTargetPolicy = ReportingPolicy.IGNORE,
    uses = [LobbyMapper::class, GameMoveMapper::class],
)
abstract class GameMapper {
    @Autowired
    private val frameSettings: GameFrameSettings? = null

    @Mapping(target = "whitePlayerTime", ignore = true)
    @Mapping(target = "blackPlayerTime", ignore = true)
    abstract fun mapToStompDto(game: Game): StompGameDto

    abstract fun mapToStompShortDto(dto: StompGameDto): StompGameShortDto

    @AfterMapping
    fun calculateRemainingTimes(
        game: Game,
        @MappingTarget dto: StompGameDto,
    ): StompGameDto =
        dto
            .copy(
                evaluation =
                    positionEvaluationDto(
                        cp = game.evaluationCp,
                        mate = game.evaluationMate,
                        depth = game.evaluationDepth,
                        bestMove = game.evaluationBestMove,
                        engine = game.evaluationEngine,
                    ),
                whitePlayerTime = game.whitePlayerTime,
                blackPlayerTime = game.blackPlayerTime,
                // A client that has just lost its connection cannot ask how long
                // it has left, so the window travels with every frame.
                disconnectGraceSeconds = frameSettings?.disconnectGraceSeconds,
                // The rake as a rate, so a client can state what a result is
                // worth before it happens ("win by abandonment and X lands on
                // your balance"). The settled amounts are sent separately, once
                // they are facts rather than a projection.
                settlementRakeBps = frameSettings?.settlementRakeBps,
                // Both players count down to the first move now due (EG-492).
                firstMoveDueAt = game.firstMoveDeadline?.time,
                firstMoveSeconds = frameSettings?.firstMoveSeconds,
            ).let {
                if (game.timeLimit == GameTimeLimit.LIMITED && game.status.isInProgress && game.moves.size > 1) {
                    val currentTime = System.currentTimeMillis()

                    game.lastMove?.let { lastMove ->
                        val difference = (currentTime - lastMove.time.toInt()).toInt()

                        when (game.currentSide) {
                            GameSide.WHITE -> {
                                if (game.whitePlayerTime > difference) {
                                    it.copy(
                                        whitePlayerTime = game.whitePlayerTime - difference,
                                    )
                                } else {
                                    it
                                }
                            }

                            GameSide.BLACK -> {
                                if (game.blackPlayerTime > difference) {
                                    it.copy(
                                        blackPlayerTime = game.blackPlayerTime - difference,
                                    )
                                } else {
                                    it
                                }
                            }

                            else -> {
                                it
                            }
                        }
                    } ?: it
                } else {
                    it
                }
            }
}
