package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.lobby.LobbyGameStatus
import java.math.BigDecimal


@JsonTypeName("LobbyFilterDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyFilterDto(
    @param:JsonProperty("bet")
    val bet: BigDecimal? = null,

    @param:JsonProperty("time")
    val time: Int? = null,

    @param:JsonProperty("timeIncrement")
    val timeIncrement: Int? = null,

    @param:JsonProperty("status")
    val status: LobbyGameStatus? = null,

    @param:JsonProperty("variant")
    val variant: GameVariant? = null,

    @param:JsonProperty("recordable")
    val recordable: Boolean? = null,

    @param:JsonProperty("nickname")
    val nickname: String? = null,

    ) {
}
