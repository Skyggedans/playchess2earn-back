package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.chess.GameVariant

/**
 * What each variant is called and how it is won, for the model (EG-794).
 *
 * Without it every recap was a standard-chess recap: an Antichess game, won by
 * losing every piece, was told as a "forced mate". The text is the rule the
 * model has to judge the moves by, so it says what changes against standard
 * chess, and what never happens in the variant.
 */
object VariantObjective {
    fun nameOf(variant: GameVariant): String =
        when (variant) {
            GameVariant.CLASSIC -> "Standard chess"
            GameVariant.CRAZY_HOUSE -> "Crazyhouse"
            GameVariant.CHESS_960 -> "Chess960 (Fischer Random)"
            GameVariant.KING_OF_HILL -> "King of the Hill"
            GameVariant.THREE_CHECK -> "Three-check"
            GameVariant.ANTICHESS -> "Antichess"
            GameVariant.ATOMIC -> "Atomic"
            GameVariant.HORDE -> "Horde"
            GameVariant.RACING_KINGS -> "Racing Kings"
        }

    fun rulesOf(variant: GameVariant): String =
        when (variant) {
            GameVariant.CLASSIC -> {
                "Standard rules. A player wins by checkmating the opponent's king."
            }

            GameVariant.CRAZY_HOUSE -> {
                "Standard rules, plus drops: a captured piece changes colour and goes to the capturer's reserve, and on any " +
                    "turn a player may, instead of moving, drop a piece from their reserve onto an empty square (a pawn never " +
                    "on the first or last rank). A drop is written with @ (N@f7). Material in reserve counts, attacks come " +
                    "fast and king safety outweighs almost everything. A player wins by checkmate."
            }

            GameVariant.CHESS_960 -> {
                "Standard rules from a shuffled back rank: the pieces behind the pawns start in one of 960 arrangements, the " +
                    "bishops on opposite colours and the king between the rooks. Castling still ends with king and rook on " +
                    "the usual squares (g1/f1 or c1/d1). Opening theory of standard chess does not apply. A player wins by " +
                    "checkmate."
            }

            GameVariant.KING_OF_HILL -> {
                "Standard rules, plus a second way to win: bringing one's own king safely to one of the four centre squares " +
                    "d4, e4, d5 or e5 wins at once. A player also wins by checkmate."
            }

            GameVariant.THREE_CHECK -> {
                "Standard rules, plus a second way to win: the first player to give check three times wins at once, so every " +
                    "check counts and an exposed king is in constant danger. A player also wins by checkmate."
            }

            GameVariant.ANTICHESS -> {
                "The objective is reversed: a player wins by losing all of their pieces, or by having no legal move. Captures " +
                    "are compulsory — whenever a capture is available the player must capture (choosing which, if several). " +
                    "The king is an ordinary piece: there is no check and no checkmate, the king can be captured, there is " +
                    "no castling, and a pawn may promote to a king. Having more material is usually a burden, not an " +
                    "advantage. Never describe this game in terms of check, mate or attacking the king."
            }

            GameVariant.ATOMIC -> {
                "Every capture is an explosion: the capturing piece, the captured piece and every piece other than a pawn on " +
                    "the eight squares around it are removed. A player wins by exploding the opponent's king, or by " +
                    "checkmate. A king may not capture, and while the two kings stand next to each other neither can be " +
                    "exploded or checked."
            }

            GameVariant.HORDE -> {
                "Uneven armies: White has a horde of 36 pawns and no king, Black has the usual pieces. Black wins by " +
                    "capturing every white piece; White wins by checkmating Black's king. White's pawns on the first rank " +
                    "may also move two squares."
            }

            GameVariant.RACING_KINGS -> {
                "A race: both sides start on the first two ranks and the first king to reach the eighth rank wins — if " +
                    "White's king gets there first, Black has one move to reach it too, and both reaching it is a draw. No " +
                    "move may give check, and nothing is ever checkmated."
            }
        }

    /**
     * Whether "checkmate", as the server records the win, is literally a
     * checkmate here. In the others it is how every win under the variant's
     * own objective is stored.
     */
    fun winsByMateOnly(variant: GameVariant): Boolean =
        variant == GameVariant.CLASSIC || variant == GameVariant.CHESS_960 || variant == GameVariant.CRAZY_HOUSE
}
