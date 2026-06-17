package com.playchess2earn.chess.spectator.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName


/**
 * A single live spectator of a game, as broadcast on
 * `/topic/game/{gameId}/spectators` and returned by the REST snapshot.
 * Short JSON keys mirror the other STOMP DTOs to keep frames small.
 */
@JsonTypeName("StompSpectatorDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompSpectatorDto(
    @param:JsonProperty("id")
    val userId: Long,

    @param:JsonProperty("n")
    val nickname: String,

    @param:JsonProperty("ra")
    val rating: Int,

    @param:JsonProperty("a")
    val avatarUrl: String? = null,
)
