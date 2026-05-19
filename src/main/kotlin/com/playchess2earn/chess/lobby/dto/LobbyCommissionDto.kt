package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import java.math.BigDecimal


@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyCommissionDto(
    @param:JsonProperty("id")
    val id: String,

    @param:JsonProperty("commission")
    val commission: BigDecimal,
)