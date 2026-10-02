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
    /** The fair-play case that took the board out of the score (EG-445); null while it counts. */
    val annulledByCaseId: Long?,
)

/**
 * How one finished board between the two ended, seated as it was played —
 * what both totals are counted from (EG-445). Scalars only, like
 * [HeadToHeadRound]: every board the two ever finished, so no entity loads.
 */
data class HeadToHeadOutcome(
    val gameId: String,
    val status: GameStatus,
    val winnerSide: GameSide?,
    val whitePlayerId: Long?,
    val blackPlayerId: Long?,
    val annulledByCaseId: Long?,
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
