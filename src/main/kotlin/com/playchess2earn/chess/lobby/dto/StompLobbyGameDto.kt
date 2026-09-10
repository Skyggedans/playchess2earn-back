package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.dto.StompUserDto
import java.math.BigDecimal
import java.util.*


@JsonTypeName("StompLobbyGameDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompLobbyGameDto(
    @param:JsonProperty("id")
    val id: String,

    @param:JsonProperty("b")
    val bet: BigDecimal? = null,

    @param:JsonProperty("t")
    val time: Int? = null,

    @param:JsonProperty("ti")
    val timeIncrement: Int? = null,

    @param:JsonProperty("tl")
    val timeLimit: GameTimeLimit? = null,

    @param:JsonProperty("mi")
    val ratingRangeMin: Int? = null,

    @param:JsonProperty("ma")
    val ratingRangeMax: Int? = null,

    @param:JsonProperty("v")
    val variant: GameVariant? = null,

    @param:JsonProperty("r")
    val recordable: Boolean? = null,
    /** Whether a result here moves a rating — see [LobbyRatingDto]. */
    @param:JsonProperty("ra")
    val rating: LobbyRatingDto? = null,

    @param:JsonProperty("s")
    val side: GameSideSelection? = null,

    @param:JsonProperty("st")
    val status: LobbyGameStatus? = null,

    @param:JsonProperty("wp")
    val whitePlayer: StompUserDto? = null,

    @param:JsonProperty("bp")
    val blackPlayer: StompUserDto? = null,

    @param:JsonProperty("wo")
    val whitePlayerOnline: Boolean? = null,

    @param:JsonProperty("bo")
    val blackPlayerOnline: Boolean? = null,

    @param:JsonProperty("co")
    val creatorOnline: Boolean? = null,

    @param:JsonProperty("cn")
    val creatorNickname: String? = null,

    @param:JsonProperty("an")
    val acceptedNickname: String? = null,

    @param:JsonProperty("c")
    val commission: BigDecimal? = null,

    @param:JsonProperty("ty")
    val type: GameType? = null,

    @param:JsonProperty("nc")
    val nicknameToChallenge: String? = null,

    @param:JsonProperty("ca")
    @param:JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date? = null,

    @param:JsonProperty("p")
    val position: Int? = null,

    @param:JsonProperty("cr")
    val creator: StompUserDto? = null,
)
