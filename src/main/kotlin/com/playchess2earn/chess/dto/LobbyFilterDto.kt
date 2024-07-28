package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.GameVariant
import com.playchess2earn.chess.enums.LobbyGameStatus
import java.math.BigDecimal

@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyFilterDto(
    @JsonProperty("bet")
    val bet: BigDecimal? = null,

    @JsonProperty("time")
    val time: Int? = null,

    @JsonProperty("timeIncrement")
    val timeIncrement: Int? = null,

    @JsonProperty("status")
    val status: LobbyGameStatus? = null,

    @JsonProperty("variant")
    val variant: GameVariant? = null,

    @JsonProperty("recordable")
    val recordable: Boolean? = null,

    @JsonProperty("nickname")
    val nickname: String? = null,

    ) {

    private constructor() : this(
        null,
        null,
        null,
        null,
        null,
        null,
        null,
    )
}
