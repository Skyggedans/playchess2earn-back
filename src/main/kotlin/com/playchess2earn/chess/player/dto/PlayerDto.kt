package com.playchess2earn.chess.player.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.player.PlayerPresence
import java.math.BigDecimal


/**
 * One leaderboard row. Rating is the headline rating, or — when the rating-type
 * bar selects a category — the player's rating in that category (null if they
 * have no played rating there). The win/draw/loss form is aggregated over the
 * player's finished games. [following] is the signed-in viewer's follow state
 * (false for anonymous).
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
    /**
     * The badge to show: the account's verified playing title when it has one,
     * otherwise the tier its headline rating earns (GM/IM/FM/CM), or null below
     * CM. Resolved by `playerTitleLabel`, so this row and a profile header can
     * never disagree about the same player.
     */
    val title: String?,
    /** The Kickstarter backer badge's label and icon key (EG-877). */
    val backerBadgeLabel: String? = null,
    val backerBadgeIcon: String? = null,
    /**
     * Whether the row is one of the platform's bots (EG-882). The catalog
     * leaves bots out, so this reads false there; carried for uniformity with
     * `UserDto.isBot`.
     */
    @param:JsonProperty("isBot")
    val isBot: Boolean = false,
    val joinedAt: Long?,
    val games: Int,
    val wins: Int,
    val draws: Int,
    val losses: Int,
    val winPct: Int,
    /**
     * Net over the player's staked finished games: the stake less the rake when
     * they won, the stake when they lost, nothing on a draw. Read from the
     * `player_stats` read model, which is built with the same expression
     * `WatchHighlightsRepository.findTopEarners` uses — deliberately not from the
     * ledger, where `GAME_RESERVE` / `GAME_RESERVE_RELEASE` are escrow movements
     * and would count a stake twice. Can be negative.
     */
    val earned: BigDecimal,
    /** Mean stake over the player's staked games; null if they never staked. */
    val avgStake: BigDecimal?,
    /** Last up-to-5 finished-game results, oldest→newest: "W" / "D" / "L". */
    val streak: List<String>,
    val presence: PlayerPresence,
    /** The board to open for a PLAYING row; null for every other presence. */
    val currentGameId: String?,
    val following: Boolean,
    /**
     * Whether the signed-in viewer may challenge this player, per the player's
     * challenge-privacy setting (Everyone → true; Friends → only friends;
     * Nobody → false). Gates the Challenge button.
     */
    val canChallenge: Boolean,
)
