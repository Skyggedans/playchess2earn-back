package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import java.math.BigDecimal

@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyCommissionDto(
    @JsonProperty("id")
    val id: String,

    @JsonProperty("commission")
    val commission: BigDecimal,
)