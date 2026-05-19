package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import jakarta.validation.constraints.Min
import java.math.BigDecimal


@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyGameCreateDto(
    @param:JsonProperty("bet")
    val bet: BigDecimal,

    @param:JsonProperty("time")
    val time: @Min(value = 0, message = "") Int,

    @param:JsonProperty("timeIncrement")
    val timeIncrement: @Min(value = 0, message = "") Int,

    @param:JsonProperty("timeLimit")
    val timeLimit: GameTimeLimit,

    @param:JsonProperty("ratingRangeMin")
    val ratingRangeMin: Int = -750,

    @param:JsonProperty("ratingRangeMax")
    val ratingRangeMax: Int = 750,

    @param:JsonProperty("variant")
    val variant: GameVariant,

    @param:JsonProperty("recordable")
    val recordable: Boolean,

    @param:JsonProperty("side")
    val side: GameSideSelection,

    @param:JsonProperty("type")
    val type: GameType,

    @param:JsonProperty("nicknameToChallenge")
    val nicknameToChallenge: String? = null,
)