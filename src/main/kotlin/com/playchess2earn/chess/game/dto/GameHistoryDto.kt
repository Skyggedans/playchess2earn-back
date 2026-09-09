package com.playchess2earn.chess.game.dto

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import java.math.BigDecimal


/**
 * One finished game in a user's profile history, expressed relative to that
 * user (the side they played, their opponent, the winning side and winnings).
 * [winnerSide] is null for a draw.
 */
data class GameHistoryDto(
    val id: String,
    val variant: GameVariant,
    val speed: Speed,
    val timeBase: Int,
    val timeIncrement: Int,
    val opponentNickname: String?,
    val opponentRating: Int?,
    val side: GameSide,
    val winnerSide: GameSide?,
    val ratingDelta: Int,
    val stake: BigDecimal,
    val money: BigDecimal,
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
     * Set only when a Tribunal confirmed the opponent cheated in THIS game and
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
)
