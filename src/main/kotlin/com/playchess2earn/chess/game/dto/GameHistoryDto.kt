package com.playchess2earn.chess.game.dto

import com.playchess2earn.chess.game.GameConclusionReason
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import java.math.BigDecimal


/**
 * One finished round in a user's profile history, expressed relative to that
 * user (the side they played in it, their opponent, the winning side and what
 * it moved). [winnerSide] is null for a draw.
 *
 * A row per round, not per game (EG-490): a rematch is a new round under the
 * same game id, so [id] repeats across the rounds of a series and
 * [roundNumber] tells them apart.
 */
data class GameHistoryDto(
    /** The game's id — the same for every round of a series. */
    val id: String,
    /** 1-based. Absent to an older client, which reads every row as round 1. */
    val roundNumber: Int = 1,
    /** Rounds the match has had so far, the one being played included; 1 for a single game. */
    val roundCount: Int = 1,
    /**
     * A fair-play verdict annulled this round (EG-445): it was played, but it is
     * nobody's win and nobody's loss. [winnerSide] still says who won it on the
     * board.
     */
    val annulled: Boolean = false,
    val variant: GameVariant,
    val speed: Speed,
    val timeBase: Int,
    val timeIncrement: Int,
    val opponentNickname: String?,
    val opponentRating: Int?,
    /**
     * The opponent was one of the platform's bots (EG-882): a free game kept
     * in the history, counted toward no stat, trophy or record.
     */
    val opponentIsBot: Boolean = false,
    val side: GameSide,
    val winnerSide: GameSide?,
    /** This round's own change; 0 for a casual round or one settled before V115. */
    val ratingDelta: Int,
    val stake: BigDecimal,
    /** What this round moved for this user — `RoundSeatSql` says how that is read. */
    val money: BigDecimal,
    /** When the round ended, epoch millis. */
    val playedAt: Long,
    /**
     * Whether this game counted for rating — see `LobbyGame.isRated`.
     *
     * Sent rather than inferred: the client used to read `stake > 0`, which is
     * only half the rule, so every free tournament game was shown as casual and
     * its rating change hidden.
     */
    val isRated: Boolean = false,
    /** Whether it was played inside a tournament. */
    val isTournament: Boolean = false,
    /**
     * The tournament's name, for the row that draws it under a trophy. Null
     * for an ordinary game, and for a tournament whose row has since gone.
     */
    val tournamentName: String? = null,
    /** Whether the player reading this history marked the game (EG-655). */
    val isBookmarked: Boolean = false,
    /**
     * Set only when a Tribunal confirmed the opponent cheated in THIS round and
     * the stake plus the platform's fee were paid back.
     *
     * Null for essentially every game ever played, which is why it is nullable
     * rather than zero: absent and "nothing was returned" are different claims,
     * and only the first is true of an ordinary game.
     */
    val fairPlayRefund: BigDecimal? = null,
    val fairPlayCaseId: Long? = null,
    /**
     * Rating points credited back, when there were any to credit.
     *
     * "Credited back", never "corrected" — rd, volatility, games played and every
     * game since are untouched (see `RatingService.adjust`). The client copy has
     * to say the same.
     */
    val fairPlayRatingRestored: Int? = null,
    /** When [fairPlayRefund] was paid, epoch millis (EG-578); null with it. */
    val fairPlayRefundPaidAt: Long? = null,
    /** The opponent's playing title (GM, IM, FM…), or null for most players. */
    val opponentTitle: String? = null,
    /**
     * The round's last position, as FEN (EG-814) — the mini board the profile
     * draws for the row. Null for a round with nothing on record.
     */
    val finalFen: String? = null,
    /** The move that led to [finalFen], as UCI (`e2e4`, `P@e4`); null with no moves. */
    val lastMove: String? = null,
    /** Full moves played: plies rounded up, so a mate on White's fourth is 4. */
    val moveCount: Int = 0,
    /** How the round ended — `Game.conclusionReason` as this round recorded it. */
    val conclusionReason: GameConclusionReason? = null,
)
