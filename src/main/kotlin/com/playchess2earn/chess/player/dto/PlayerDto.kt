package com.playchess2earn.chess.player.dto

import com.playchess2earn.chess.player.PlayerPresence


/**
 * One leaderboard row. Rating is the headline rating, or — when the rating-type
 * bar selects a category — the player's rating in that category (null if they
 * have no played rating there). The win/draw/loss form is aggregated over the
 * player's finished games. [following] is the signed-in viewer's follow state
 * (false for anonymous). Money columns (earnings, average stake) are not modelled yet.
 */
data class PlayerDto(
    val id: Long,
    val nickname: String,
    val avatarUrl: String?,
    val country: String?,
    /** Headline rating, or the selected category's rating (null if unrated there). */
    val rating: Int?,
    /** Rating change from the player's most recent rated game (0 if none). */
    val trend: Int,
    /** Tier badge derived from the headline rating (GM/IM/FM/CM), or null below CM. */
    val title: String?,
    val joinedAt: Long?,
    val games: Int,
    val wins: Int,
    val draws: Int,
    val losses: Int,
    val winPct: Int,
    /** Last up-to-5 finished-game results, oldest→newest: "W" / "D" / "L". */
    val streak: List<String>,
    val presence: PlayerPresence,
    val following: Boolean,
    /**
     * Whether the signed-in viewer may challenge this player, per the player's
     * challenge-privacy setting (Everyone → true; Friends → only friends;
     * Nobody → false). Gates the Challenge button.
     */
    val canChallenge: Boolean,
)
