package com.playchess2earn.chess.tournament

/**
 * How one tournament game ended, from the pairing's point of view.
 *
 * [VOID] is a pairing that produced no result the arena can score — the game was
 * still open when the finish grace ran out, or it was aborted before either side
 * could be credited. It scores zero for both and is deliberately distinct from a
 * [DRAW], which pays a point each.
 */
enum class TournamentPairingResult {
    WHITE,
    BLACK,
    DRAW,
    VOID,
    ;

    /** The score white earned, as the arena counts it (1 / 0.5 / 0). */
    val scoreWhite: Double
        get() =
            when (this) {
                WHITE -> 1.0
                BLACK -> 0.0
                DRAW -> 0.5
                VOID -> 0.0
            }
}
