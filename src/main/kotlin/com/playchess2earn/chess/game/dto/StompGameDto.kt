package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.PositionEvaluationDto
import com.playchess2earn.chess.lobby.dto.StompLobbyGameDto


@JsonTypeName("StompGameDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
data class StompGameDto(
    // Short DTO fields
    @param:JsonProperty("id")
    val id: String,

    @param:JsonProperty("f")
    val fen: String? = null,

    @param:JsonProperty("wt")
    val whitePlayerTime: Int? = null,

    @param:JsonProperty("bt")
    val blackPlayerTime: Int? = null,

    @param:JsonProperty("hm")
    val halfMoves: Int? = null,

    @param:JsonProperty("fm")
    val fullMoves: Int? = null,

    @param:JsonProperty("lm")
    val lastMove: StompGameMoveDto? = null,

    @param:JsonProperty("on")
    val offerNickname: String? = null,

    @param:JsonProperty("s")
    val status: GameStatus? = null,

    @param:JsonProperty("c")
    val currentSide: GameSide? = null,

    @param:JsonProperty("w")
    val winnerSide: GameSide? = null,

    @param:JsonProperty("rn")
    val currentRoundNumber: Int? = null,

    @param:JsonProperty("ro")
    val rematchOffered: Boolean? = null,

    @param:JsonProperty("ev")
    val evaluation: PositionEvaluationDto? = null,

    // Extended fields
    @param:JsonProperty("wp")
    val whitePlayerNickname: String? = null,

    @param:JsonProperty("bp")
    val blackPlayerNickname: String? = null,

    @param:JsonProperty("ws")
    val whitePlayerScore: Int? = null,

    @param:JsonProperty("bs")
    val blackPlayerScore: Int? = null,

    @param:JsonProperty("m")
    val moves: List<StompGameMoveDto>? = null,

    @param:JsonProperty("tl")
    val timeLimit: GameTimeLimit? = null,

    @param:JsonProperty("l")
    val lobby: StompLobbyGameDto? = null,

    @param:JsonProperty("wrd")
    val whiteRatingDelta: Int? = null,

    @param:JsonProperty("brd")
    val blackRatingDelta: Int? = null,
)
