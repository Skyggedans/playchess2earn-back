package com.playchess2earn.chess.game

import java.time.Instant

/**
 * One board two players have finished against each other.
 *
 * Scalars only, and for the same reason as [ProfileStatsSeat]: [Game.allMoves]
 * is an EAGER `@OneToMany`, so loading a well-matched pair's shared history as
 * entities would drag every move of every board into memory to render a list of
 * results.
 *
 * [whitePlayerId] is the seat as it was in THAT board, not in the one being
 * watched — colours swap between matches and between the rounds of one match
 * (EG-501), so it is what lets the service put each player back in their own
 * column.
 */
data class HeadToHeadRound(
    val gameId: String,
    val roundNumber: Int,
    val endedAt: Instant?,
    val winnerSide: GameSide?,
    val whitePlayerId: Long?,
    val whiteRatingDelta: Int?,
    val whiteRatingAfter: Int?,
    val blackRatingDelta: Int?,
    val blackRatingAfter: Int?,
)

/**
 * How many boards ended a given way with a given player in the white seat.
 *
 * Grouped rather than listed because the header score counts every meeting the
 * two have ever had, while the list below it shows only the most recent page of
 * them.
 */
data class HeadToHeadTally(
    val whitePlayerId: Long?,
    val winnerSide: GameSide?,
    val boards: Long,
)

/**
 * Who is sitting at the board being watched.
 *
 * Read as a projection so resolving two ids does not load the match entity —
 * and with it every move of every round it holds.
 */
data class HeadToHeadSeats(
    val whitePlayerId: Long?,
    val whiteNickname: String?,
    val blackPlayerId: Long?,
    val blackNickname: String?,
)
