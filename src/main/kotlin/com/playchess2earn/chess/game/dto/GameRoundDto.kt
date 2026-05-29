package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.chess.PositionEvaluationDto


@JsonInclude(JsonInclude.Include.NON_NULL)
data class GameRoundDto(
    @param:JsonProperty("number")
    val number: Int,

    @param:JsonProperty("status")
    val status: GameStatus,

    @param:JsonProperty("fen")
    val fen: String? = null,

    @param:JsonProperty("winnerSide")
    val winnerSide: GameSide? = null,

    @param:JsonProperty("moves")
    val moves: List<StompGameMoveDto>,

    @param:JsonProperty("recordingStartedAt")
    val recordingStartedAt: Long? = null,

    @param:JsonProperty("evaluation")
    val evaluation: PositionEvaluationDto? = null,
)
