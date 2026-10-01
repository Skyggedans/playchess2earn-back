package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.game.GameConclusionReason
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
    // The standing offer's id (EG-478) -- see StompGameDto. An offer is
    // announced on this frame, so the name must match StompGameDto's.
    @param:JsonProperty("oid")
    val offerId: String? = null,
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
    // The series score, one win per decisive round. Carried here because the
    // frame that ends a round is this one, and the result card's headline
    // figure used to be whatever the subscribe-time frame had said.
    @param:JsonProperty("ws")
    val whitePlayerScore: Int? = null,
    @param:JsonProperty("bs")
    val blackPlayerScore: Int? = null,
    @param:JsonProperty("ev")
    val evaluation: PositionEvaluationDto? = null,
    @param:JsonProperty("wrd")
    val whiteRatingDelta: Int? = null,
    @param:JsonProperty("brd")
    val blackRatingDelta: Int? = null,
    // Mirrors StompGameDto — the terminal frame arrives as a short DTO, and it is
    // the one the result screen reads the payout breakdown and the ending from.
    // Property names must match StompGameDto exactly or MapStruct silently maps
    // them to null. That applies to `concludedBy` / `conclusionReason` below too;
    // GameMapperShortDtoTest is what keeps the two files honest.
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
    // The first move now due and its window (EG-492) -- see StompGameDto.
    @param:JsonProperty("fmd")
    val firstMoveDueAt: Long? = null,
    @param:JsonProperty("fmw")
    val firstMoveSeconds: Long? = null,
    /**
     * Who ended the game by choosing to -- the resigner, or whoever proposed the
     * draw that was accepted -- and which rule ended it.
     *
     * Orthogonal and complementary: [conclusionReason] says what ended the game,
     * [concludedBy] says whose decision it was, and [concludedBy] is null exactly
     * when a rule produced the ending on its own. Together they are what lets the
     * result screen write "You resigned" or "Draw by agreement" instead of
     * re-deriving an ending from the FEN and the winning side. A round voided by
     * a player's absence names that player: a void has no winner to say it.
     */
    @param:JsonProperty("cb")
    val concludedBy: String? = null,
    @param:JsonProperty("cr")
    val conclusionReason: GameConclusionReason? = null,
)
