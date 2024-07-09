package com.playchess2earn.chess.dto.stomp

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompGameMoveDto(
    @JsonProperty("f")
    val fromSquare: String,

    @JsonProperty("t")
    val toSquare: String,

    @JsonProperty("s")
    val san: String? = null,

    @JsonProperty("u")
    val uci: String,

    @JsonProperty("tm")
    val time: Long,

    @JsonProperty("p")
    val promotion: Char? = null,

    @JsonProperty("d")
    val isDrop: Boolean? = null,

    @JsonProperty("n")
    val number: Int,
)