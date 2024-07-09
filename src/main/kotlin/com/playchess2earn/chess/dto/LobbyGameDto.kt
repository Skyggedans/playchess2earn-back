package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.*
import java.math.BigDecimal
import java.util.*

@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyGameDto(
    @JsonProperty("id")
    val id: String? = null,

    @JsonProperty("creator")
    val creator: UserDto,

    @JsonProperty("bet")
    val bet: BigDecimal,

    @JsonProperty("time")
    val time: Int,

    @JsonProperty("timeIncrement")
    val timeIncrement: Int,

    @JsonProperty("timeLimit")
    val timeLimit: GameTimeLimit,

    @JsonProperty("ratingRangeMin")
    val ratingRangeMin: Int,

    @JsonProperty("ratingRangeMax")
    val ratingRangeMax: Int,

    @JsonProperty("variant")
    val variant: GameVariant,

    @JsonProperty("recordable")
    val recordable: Boolean,

    @JsonProperty("side")
    val side: GameSideSelection,

    @JsonProperty("status")
    val status: LobbyGameStatus,

    @JsonProperty("whitePlayer")
    val whitePlayer: UserDto?,

    @JsonProperty("blackPlayer")
    val blackPlayer: UserDto?,

    @JsonProperty("whitePlayerOnline")
    val whitePlayerOnline: Boolean,

    @JsonProperty("blackPlayerOnline")
    val blackPlayerOnline: Boolean,

    @JsonProperty("creatorNickname")
    val creatorNickname: String,

    @JsonProperty("acceptedNickname")
    val acceptedNickname: String? = null,

    @JsonProperty("commission")
    val commission: BigDecimal,

    @JsonProperty("type")
    val type: GameType,

    @JsonProperty("nicknameToChallenge")
    val nicknameToChallenge: String? = null,

    @JsonProperty("position")
    val position: Int? = null,

    @JsonProperty("createdAt")
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date,
)