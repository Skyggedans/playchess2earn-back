package com.playchess2earn.chess.game


import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import java.math.BigDecimal
import java.util.Date

/**
 * One finished game as the player who is being looked at saw it.
 *
 * Scalars only, and deliberately so: [Game.allMoves] is an EAGER `@OneToMany`,
 * so loading a heavy player's whole history as entities would drag every move
 * of every game into memory to count wins. This is what the aggregate reads
 * instead.
 *
 * Seat, not game — [ratingDelta] and [isDisconnect] are already expressed from
 * this player's side, and the opponent's fields are the other side's.
 */
data class ProfileStatsSeat(
    val gameId: String,
    val playedAt: Date,
    val winnerSide: GameSide?,
    val status: GameStatus,
    val bet: BigDecimal,
    val type: GameType,
    val variant: GameVariant,
    val timeLimit: GameTimeLimit,
    val timeBase: Int,
    val timeIncrement: Int,
    val durationMs: Long?,
    val whitePlayerId: Long?,
    val whiteNickname: String?,
    val blackNickname: String?,
    val whiteRatingDelta: Int?,
    val blackRatingDelta: Int?,
)
