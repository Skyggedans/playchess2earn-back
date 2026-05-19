package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.game.GameAction
import com.playchess2earn.chess.game.GameInteraction


@JsonTypeName("StompGameInteractionDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompGameInteractionDto(
    @param:JsonProperty(value = "a")
    val action: GameAction,

    @param:JsonProperty(value = "i")
    val interaction: GameInteraction,
)