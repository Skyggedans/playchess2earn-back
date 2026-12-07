package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.shared.chess.GameVariant
import java.math.BigDecimal

/**
 * The Watch hub's side rail: what the day's money has been doing.
 *
 * Two boards with two windows, because they answer different questions. Pools
 * are "what is worth watching", so they cover the last 24 hours and include
 * everything still running. Earnings are "who won today", which resets at
 * midnight UTC or it is not a day.
 *
 * [JsonTypeName] on all three: the cache serialiser is polymorphic, and without
 * a logical name the fully-qualified class name is baked into every cached
 * entry -- which is what `RedisMapperRoundtripTest` exists to catch.
 */
@JsonTypeName("WatchHighlightsDto")
data class WatchHighlightsDto(
    val topPools: List<WatchPoolRowDto>,
    val topEarners: List<WatchEarnerRowDto>,
)

@JsonTypeName("WatchPoolRowDto")
data class WatchPoolRowDto(
    val rank: Int,
    val gameId: String,
    val whiteNickname: String?,
    val blackNickname: String?,
    val variant: GameVariant,
    val pool: BigDecimal,
    val live: Boolean,
    /** Whether a seat is one of the platform's bots (EG-882); bot games stake nothing, so this rail rarely sees one. */
    val whiteIsBot: Boolean = false,
    val blackIsBot: Boolean = false,
)

/**
 * A win rate is not on the wire: it is [wins] over [games], and sending a
 * rounded percentage as well would let the two disagree.
 */
@JsonTypeName("WatchEarnerRowDto")
data class WatchEarnerRowDto(
    val rank: Int,
    val userId: Long,
    val nickname: String,
    val avatarUrl: String?,
    val games: Long,
    val wins: Long,
    val profit: BigDecimal,
)
