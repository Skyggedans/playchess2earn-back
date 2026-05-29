package com.playchess2earn.chess.shared.chess

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


@JsonInclude(JsonInclude.Include.NON_NULL)
data class PositionEvaluationDto(
    @param:JsonProperty("cp")
    val cp: Int? = null,

    @param:JsonProperty("mate")
    val mate: Int? = null,

    @param:JsonProperty("depth")
    val depth: Int? = null,

    @param:JsonProperty("bestMove")
    val bestMove: String? = null,

    @param:JsonProperty("engine")
    val engine: String? = null,
)

fun positionEvaluationDto(
    cp: Int?,
    mate: Int?,
    depth: Int?,
    bestMove: String?,
    engine: String?,
): PositionEvaluationDto? =
    if (cp == null && mate == null && depth == null && bestMove == null && engine == null) {
        null
    } else {
        PositionEvaluationDto(
            cp = cp,
            mate = mate,
            depth = depth,
            bestMove = bestMove,
            engine = engine,
        )
    }
