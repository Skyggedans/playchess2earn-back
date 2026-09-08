package com.playchess2earn.chess.player.dto

import com.fasterxml.jackson.annotation.JsonTypeName
import java.math.BigDecimal

/**
 * The players catalog's weekly money rail.
 *
 * A week rather than the Watch hub's day, because this rail sits next to a
 * catalog people browse rather than a hub they drop into: "who is winning this
 * week" survives a quiet Tuesday, "who won today" does not.
 *
 * [JsonTypeName] on both: the cache serialiser is polymorphic, and without a
 * logical name the fully-qualified class name is baked into every cached entry —
 * which is what `RedisMapperRoundtripTest` exists to catch.
 */
@JsonTypeName("PlayersTopEarnersDto")
data class PlayersTopEarnersDto(
    /** The window this covers, as an opaque label the client renders verbatim. */
    val period: String,
    val rows: List<PlayerEarnerRowDto>,
)

/**
 * A win rate is not on the wire: it is [wins] over [games], and sending a
 * rounded percentage as well would let the two disagree.
 */
@JsonTypeName("PlayerEarnerRowDto")
data class PlayerEarnerRowDto(
    val rank: Int,
    val userId: Long,
    val nickname: String,
    val avatarUrl: String?,
    val country: String?,
    val title: String?,
    val games: Long,
    val wins: Long,
    /** Net winnings inside the window. Always positive — the board keeps only those. */
    val earned: BigDecimal,
    /** This window minus the one before it. Negative when the player is cooling off. */
    val delta: BigDecimal,
)
