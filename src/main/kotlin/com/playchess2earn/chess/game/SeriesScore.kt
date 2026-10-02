package com.playchess2earn.chess.game

/** One round's part in a series score: how it ended, who sat where, and whether a verdict took it out. */
data class RoundOutcome(
    val status: GameStatus?,
    val winnerSide: GameSide?,
    val whitePlayerId: Long?,
    val blackPlayerId: Long?,
    val isAnnulled: Boolean,
)

/**
 * The series score: one definition, for every screen that shows one (EG-445).
 *
 * A round is one win for the player who won it when it reached a real
 * conclusion ([GameStatus.FINISHED] — a voided round, `CANCEL`, is not one),
 * had a winner (a draw credits neither side) and was not taken out by a
 * fair-play verdict. Credited to the player, through the round's own seats:
 * every rematch swaps the colours (EG-501), so a colour says nothing about who
 * won across rounds. The frames' `ws`/`bs`, the head-to-head panel's two totals
 * and the synthesized frames all count with this.
 */
object SeriesScore {
    fun winsByPlayer(rounds: Iterable<RoundOutcome>): Map<Long, Int> =
        rounds
            .mapNotNull { it.winnerId() }
            .groupingBy { it }
            .eachCount()

    private fun RoundOutcome.winnerId(): Long? =
        when {
            status !in GameStatus.FINISHED || isAnnulled -> null
            winnerSide == GameSide.WHITE -> whitePlayerId
            winnerSide == GameSide.BLACK -> blackPlayerId
            else -> null
        }
}

/** This round's part in its series' score, seated as it was played. */
val GameRound.outcome: RoundOutcome
    get() = seats.let { RoundOutcome(status, winnerSide, it.whitePlayerId, it.blackPlayerId, annulledByCaseId != null) }
