package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.chess.PositionEvaluationDto
import java.math.BigDecimal

@JsonTypeName("StompGameShortDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
data class StompGameShortDto(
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
    @param:JsonProperty("wrd")
    val whiteRatingDelta: Int? = null,
    @param:JsonProperty("brd")
    val blackRatingDelta: Int? = null,
    // Mirrors StompGameDto — the terminal frame arrives as a short DTO, and it is
    // the one the result screen reads the payout breakdown from. Property names
    // must match StompGameDto exactly or MapStruct silently maps them to null.
    @param:JsonProperty("stk")
    val stakeAmount: BigDecimal? = null,
    @param:JsonProperty("rk")
    val rakeAmount: BigDecimal? = null,
    @param:JsonProperty("stl")
    val settled: Boolean? = null,
    @param:JsonProperty("dg")
    val disconnectGraceSeconds: Long? = null,
    @param:JsonProperty("rkb")
    val settlementRakeBps: Int? = null,
)
