package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.shared.chess.PositionEvaluationDto

/**
 * A move: what a client sends to `/app/game/{id}/move`, and what a frame
 * carries as `lm` and in `m`.
 *
 * `ignoreUnknown` for the reason given on [StompGameInteractionDto]: the STOMP
 * converter's mapper fails on a key this class does not declare, and a move
 * that fails conversion is dropped with no error frame.
 */
@JsonTypeName("StompGameMoveDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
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
    /**
     * The round the client is playing in (EG-478); the server refuses a move for
     * a round the board has left — the ply alone matches a late first move
     * against the next round's. Zero, as for [number], is not checked. Read off
     * a client's move only: a frame names its round once, as its own `rn`.
     */
    @param:JsonProperty("rn", access = JsonProperty.Access.WRITE_ONLY)
    val roundNumber: Int = 0,
    /** Offset from recording start in ms. Null for non-recordable games. */
    @param:JsonProperty("vo")
    val videoOffsetMs: Long? = null,
    @param:JsonProperty("ev")
    val evaluation: PositionEvaluationDto? = null,
)
