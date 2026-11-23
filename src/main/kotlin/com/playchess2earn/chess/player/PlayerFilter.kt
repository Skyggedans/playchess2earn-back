package com.playchess2earn.chess.player

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed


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
    /**
     * Keep only players on the site and not at a board: connected, active or
     * idle, and visible to this viewer.
     *
     * Idle is not excluded: "online" here means "on the site", and the row's
     * presence dot still tells the two apart (EG-802).
     */
    val online: Boolean,
    /** Keep only players connected but idle. Served, though no chip sends it; a subset of [online]. */
    val idle: Boolean,
    /**
     * Playing titles to keep, uppercased and whitelisted by [PlayerTitleFilter].
     *
     * Matched against the badge the row actually shows — the verified
     * `users.title` when there is one, the rating tier otherwise — because that
     * is the only definition a user can check against the row in front of them.
     */
    val titles: List<String>,
    val speeds: List<Speed>,
    val stakes: List<StakeBucket>,
    /** Rating-type bar: sort by the player's rating in this variant (not a filter). */
    val categoryVariant: GameVariant?,
    /** Rating-type bar: sort by the player's rating in this speed (not a filter). */
    val categorySpeed: Speed?,
)
