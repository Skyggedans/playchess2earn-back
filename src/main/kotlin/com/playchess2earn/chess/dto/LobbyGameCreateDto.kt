package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.GameSideSelection
import com.playchess2earn.chess.enums.GameTimeLimit
import com.playchess2earn.chess.enums.GameType
import com.playchess2earn.chess.enums.GameVariant
import jakarta.validation.constraints.Min
import java.math.BigDecimal

@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyGameCreateDto(
    @JsonProperty("bet")
    val bet: BigDecimal,

    @JsonProperty("time")
    val time: @Min(value = 0, message = "") Int,

    @JsonProperty("timeIncrement")
    val timeIncrement: @Min(value = 0, message = "") Int,

    @JsonProperty("timeLimit")
    val timeLimit: GameTimeLimit,

    @JsonProperty("ratingRangeMin")
    val ratingRangeMin: Int = -750,

    @JsonProperty("ratingRangeMax")
    val ratingRangeMax: Int = 750,

    @JsonProperty("variant")
    val variant: GameVariant,

    @JsonProperty("recordable")
    val recordable: Boolean,

    @JsonProperty("side")
    val side: GameSideSelection,

    @JsonProperty("type")
    val type: GameType,

    @JsonProperty("nicknameToChallenge")
    val nicknameToChallenge: String? = null,
)