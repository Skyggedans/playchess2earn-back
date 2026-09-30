package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.chess.PositionEvaluationDto


@JsonTypeName("StompGameMoveDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompGameMoveDto(
    /** Null for a drop: the piece comes from the hand, which is no square. */
    @param:JsonProperty("f")
    val fromSquare: String? = null,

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

    /**
     * The ply the client is playing, 1-based within the round; the server refuses
     * a move naming another ply. Zero — the default, and what a client that sends
     * no `n` (or `"n": null`) arrives as — is not checked.
     */
    @param:JsonProperty("n")
    val number: Int = 0,

    /** Offset from recording start in ms. Null for non-recordable games. */
    @param:JsonProperty("vo")
    val videoOffsetMs: Long? = null,

    @param:JsonProperty("ev")
    val evaluation: PositionEvaluationDto? = null,
)
