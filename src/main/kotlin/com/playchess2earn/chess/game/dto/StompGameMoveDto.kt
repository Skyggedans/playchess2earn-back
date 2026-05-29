package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.chess.PositionEvaluationDto


@JsonTypeName("StompGameMoveDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompGameMoveDto(
    @param:JsonProperty("f")
    val fromSquare: String,

    @param:JsonProperty("t")
    val toSquare: String,

    @param:JsonProperty("s")
    val san: String? = null,

    @param:JsonProperty("u")
    val uci: String,

    @param:JsonProperty("tm")
    val time: Long,

    @param:JsonProperty("p")
    val promotion: Char? = null,

    @param:JsonProperty("d")
    val isDrop: Boolean? = null,

    @param:JsonProperty("n")
    val number: Int,

    /** Offset from recording start in ms. Null for non-recordable games. */
    @param:JsonProperty("vo")
    val videoOffsetMs: Long? = null,

    @param:JsonProperty("ev")
    val evaluation: PositionEvaluationDto? = null,
)
