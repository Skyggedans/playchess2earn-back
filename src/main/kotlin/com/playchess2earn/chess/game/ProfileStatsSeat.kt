package com.playchess2earn.chess.game


import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import java.math.BigDecimal
import java.util.Date

/**
 * One finished round as the player who is being looked at saw it (EG-490):
 * the seat they had in it, its result, what it did to their rating and who
 * they played.
 *
 * Scalars only, and deliberately so: [Game.allMoves] is an EAGER `@OneToMany`,
 * so loading a heavy player's whole history as entities would drag every move
 * of every game into memory to count wins. This is what the aggregate reads
 * instead.
 *
 * A round, not a game: a rematch is a new round under the same [gameId], so
 * several seats can share it, and [durationMs] — the game's engaged time across
 * all its rounds — must be counted once per game, not once per seat.
 */
data class ProfileStatsSeat(
    val gameId: String,
    val roundNumber: Int,
    val playedAt: Date,
    val side: GameSide,
    val winnerSide: GameSide?,
    /** A fair-play verdict annulled the round (EG-445): played, nobody's result. */
    val annulled: Boolean,
    val status: GameStatus,
    val bet: BigDecimal,
    val type: GameType,
    val variant: GameVariant,
    val timeLimit: GameTimeLimit,
    val timeBase: Int,
    val timeIncrement: Int,
    val durationMs: Long?,
    val opponentNickname: String?,
    val ratingDelta: Int?,
)
