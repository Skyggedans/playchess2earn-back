package com.playchess2earn.chess.dto.stomp

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.GameAction
import com.playchess2earn.chess.enums.GameInteraction

@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompGameInteractionDto(
    @JsonProperty(value = "a")
    val action: GameAction,

    @JsonProperty(value = "i")
    val interaction: GameInteraction,
)