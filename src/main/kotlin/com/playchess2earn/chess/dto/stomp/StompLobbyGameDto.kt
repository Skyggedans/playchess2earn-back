package com.playchess2earn.chess.dto.stomp

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.*
import java.math.BigDecimal
import java.util.*

@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompLobbyGameDto(
    @JsonProperty("id")
    val id: String,

    @JsonProperty("b")
    val bet: BigDecimal? = null,

    @JsonProperty("t")
    val time: Int? = null,

    @JsonProperty("ti")
    val timeIncrement: Int? = null,

    @JsonProperty("tl")
    val timeLimit: GameTimeLimit? = null,

    @JsonProperty("mi")
    val ratingRangeMin: Int? = null,

    @JsonProperty("ma")
    val ratingRangeMax: Int? = null,

    @JsonProperty("v")
    val variant: GameVariant? = null,

    @JsonProperty("r")
    val recordable: Boolean? = null,

    @JsonProperty("s")
    val side: GameSideSelection? = null,

    @JsonProperty("st")
    val status: LobbyGameStatus? = null,

    @JsonProperty("wp")
    val whitePlayer: StompUserDto? = null,

    @JsonProperty("bp")
    val blackPlayer: StompUserDto? = null,

    @JsonProperty("wo")
    val whitePlayerOnline: Boolean? = null,

    @JsonProperty("bo")
    val blackPlayerOnline: Boolean? = null,

    @JsonProperty("cn")
    val creatorNickname: String? = null,

    @JsonProperty("an")
    val acceptedNickname: String? = null,

    @JsonProperty("c")
    val commission: BigDecimal? = null,

    @JsonProperty("ty")
    val type: GameType? = null,

    @JsonProperty("nc")
    val nicknameToChallenge: String? = null,

    @JsonProperty("ca")
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date? = null,

    @JsonProperty("p")
    val position: Int? = null,

    @JsonProperty("cr")
    val creator: StompUserDto? = null,
)