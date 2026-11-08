package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import java.math.BigDecimal


@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyGameCreateDto(
    /**
     * Zero is a real value -- a free game -- so the floor is zero, not a cent.
     *
     * A NEGATIVE bet was accepted here and only bit one step later: `acceptGame`
     * hands it to `moneyService.reserve`, which subtracts it and so PAYS the
     * player joining. Same defect the commission floor exists to stop.
     *
     * Whole cents only: an escrow of 5.005 is kept as 5.01, and cancelling it
     * handed back a cent nobody paid (EG-692).
     */
    @param:JsonProperty("bet")
    @field:DecimalMin(value = "0.0", message = "")
    @field:Digits(integer = 16, fraction = 2)
    val bet: BigDecimal,

    @param:JsonProperty("time")
    @field:Min(value = 0, message = "")
    val time: Int,

    @param:JsonProperty("timeIncrement")
    @field:Min(value = 0, message = "")
    val timeIncrement: Int,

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

    /** No nickname is wider than the column it is stored in; past it the posting failed with a 409 (EG-500). */
    @param:JsonProperty("nicknameToChallenge")
    @field:Size(max = 255, message = "length")
    val nicknameToChallenge: String? = null,

    /**
     * Whether the creator's device can share a whole screen, sent with a Full
     * create (GR-PRES-17, EG-639): the seat is then held to camera, microphone
     * and the screen, or to camera and microphone when false. Absent from a
     * client that does not declare, which leaves the seat undeclared; an Off
     * board stores nothing either way.
     */
    @param:JsonProperty("screenCapable")
    val screenCapable: Boolean? = null,
)