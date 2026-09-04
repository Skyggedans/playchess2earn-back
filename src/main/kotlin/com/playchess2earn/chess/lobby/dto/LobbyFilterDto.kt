package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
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

    /**
     * The time-control bucket, matched as a range rather than exactly.
     *
     * [time] and [timeIncrement] are exact-match, which is right for "3+2" and
     * useless for "any blitz game". Speed is derived from both, so the query
     * range-matches `time + 40 * timeIncrement` against the bucket's bounds --
     * the same arithmetic [com.playchess2earn.chess.shared.chess.SpeedClassifier]
     * uses, so a filter and a game cannot disagree about which bucket it is in.
     */
    @param:JsonProperty("speed")
    val speed: Speed? = null,

    @param:JsonProperty("recordable")
    val recordable: Boolean? = null,

    @param:JsonProperty("nickname")
    val nickname: String? = null,

    ) {
}
