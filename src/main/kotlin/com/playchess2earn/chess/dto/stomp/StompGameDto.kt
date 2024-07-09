package com.playchess2earn.chess.dto.stomp

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.GameSide
import com.playchess2earn.chess.enums.GameStatus
import com.playchess2earn.chess.enums.GameTimeLimit

@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompGameDto(
    // Short DTO fields
    @JsonProperty("id")
    val id: String,

    @JsonProperty("f")
    val fen: String? = null,

    @JsonProperty("wt")
    val whitePlayerTime: Int? = null,

    @JsonProperty("bt")
    val blackPlayerTime: Int? = null,

    @JsonProperty("hm")
    val halfMoves: Int? = null,

    @JsonProperty("fm")
    val fullMoves: Int? = null,

    @JsonProperty("lm")
    val lastMove: StompGameMoveDto? = null,

    @JsonProperty("on")
    val offerNickname: String? = null,

    @JsonProperty("s")
    val status: GameStatus? = null,

    @JsonProperty("c")
    val currentSide: GameSide? = null,

    @JsonProperty("w")
    val winnerSide: GameSide? = null,

    @JsonProperty("tp")
    val timesPlayed: Int? = null,

    @JsonProperty("ro")
    val rematchOffered: Boolean? = null,

    // Extended fields
    @JsonProperty("wp")
    val whitePlayerNickname: String? = null,

    @JsonProperty("bp")
    val blackPlayerNickname: String? = null,

    @JsonProperty("ws")
    val whitePlayerScore: Int? = null,

    @JsonProperty("bs")
    val blackPlayerScore: Int? = null,

    @JsonProperty("m")
    val moves: List<StompGameMoveDto>? = null,

    @JsonProperty("tl")
    val timeLimit: GameTimeLimit? = null,

    @JsonProperty("l")
    val lobby: StompLobbyGameDto? = null,
)