package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.user.dto.UserDto
import java.math.BigDecimal
import java.util.*


@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyGameDto(
    @param:JsonProperty("id")
    val id: String,

    @param:JsonProperty("creator")
    val creator: UserDto,

    @param:JsonProperty("bet")
    val bet: BigDecimal,

    @param:JsonProperty("time")
    val time: Int,

    @param:JsonProperty("timeIncrement")
    val timeIncrement: Int,

    @param:JsonProperty("timeLimit")
    val timeLimit: GameTimeLimit,

    @param:JsonProperty("ratingRangeMin")
    val ratingRangeMin: Int,

    @param:JsonProperty("ratingRangeMax")
    val ratingRangeMax: Int,

    @param:JsonProperty("variant")
    val variant: GameVariant,

    @param:JsonProperty("recordable")
    val recordable: Boolean,
    /** Whether a result here moves a rating — see [LobbyRatingDto]. */
    @param:JsonProperty("rating")
    val rating: LobbyRatingDto? = null,

    @param:JsonProperty("side")
    val side: GameSideSelection,

    @param:JsonProperty("status")
    val status: LobbyGameStatus,

    @param:JsonProperty("whitePlayer")
    val whitePlayer: UserDto?,

    @param:JsonProperty("blackPlayer")
    val blackPlayer: UserDto?,

    @param:JsonProperty("whitePlayerOnline")
    val whitePlayerOnline: Boolean,

    @param:JsonProperty("blackPlayerOnline")
    val blackPlayerOnline: Boolean,

    /**
     * Whether the creator has a live STOMP session. The only presence signal a
     * WAIT row can carry: both player seats are still empty there, so
     * [whitePlayerOnline]/[blackPlayerOnline] are always false until someone
     * accepts. Computed in [com.playchess2earn.chess.lobby.LobbyMapper].
     */
    @param:JsonProperty("creatorOnline")
    val creatorOnline: Boolean = false,

    @param:JsonProperty("creatorNickname")
    val creatorNickname: String,

    @param:JsonProperty("acceptedNickname")
    val acceptedNickname: String? = null,

    @param:JsonProperty("commission")
    val commission: BigDecimal,

    @param:JsonProperty("type")
    val type: GameType,

    @param:JsonProperty("nicknameToChallenge")
    val nicknameToChallenge: String? = null,

    @param:JsonProperty("position")
    val position: Int? = null,

    @param:JsonProperty("createdAt")
    @param:JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date,
)
