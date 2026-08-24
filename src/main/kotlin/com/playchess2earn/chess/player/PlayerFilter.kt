package com.playchess2earn.chess.player

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.rating.PlayerTitle


/**
 * The leaderboard filter set, parsed from the request. Empty collections / nulls
 * mean "no constraint on this dimension".
 */
data class PlayerFilter(
    val ratingMin: Int?,
    val ratingMax: Int?,
    val country: String?,
    val search: String?,
    /** Keep only players currently in a game. */
    val playing: Boolean,
    /** Keep only players connected now but not in a game. */
    val online: Boolean,
    val titles: List<PlayerTitle>,
    val speeds: List<Speed>,
    val stakes: List<StakeBucket>,
    /** Rating-type bar: sort by the player's rating in this variant (not a filter). */
    val categoryVariant: GameVariant?,
    /** Rating-type bar: sort by the player's rating in this speed (not a filter). */
    val categorySpeed: Speed?,
)
