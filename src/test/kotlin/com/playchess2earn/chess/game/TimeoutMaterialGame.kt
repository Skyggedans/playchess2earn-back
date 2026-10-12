package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.scalachesswrapper.LichessGame

/**
 * Games played from the start to a flag against a side with, or without, a
 * way to mate (EG-533). Each was found by a search over legal games and is
 * kept as its moves, so a test replays it through the same wrapper the server
 * judges a flag with; [placement] pins the position it reaches.
 *
 * The side to move is the side whose flag falls: every timeout is judged with
 * the flagged side on move. [standingSideCannotMate] is scalachess's answer
 * for the other side, the one whose flag stands.
 */
enum class TimeoutMaterialGame(
    val variant: GameVariant,
    val ucis: String,
    val placement: String,
    val standingSideCannotMate: Boolean,
    val startFen: String? = null,
) {
    /** Black has a lone king; white, with a queen and two rooks, is on move. */
    LONE_BLACK_KING(
        GameVariant.CLASSIC,
        "e2e4 h7h5 d1h5 d7d5 h5d5 f7f5 d5b7 d8d2 c1d2 g7g5 d2g5 h8h2 g5e7 g8f6 h1h2 f6h7 " +
            "e4f5 c7c6 h2h7 b8a6 e7f8 a6b4 b7a8 b4a6 a8c6 e8f8 h7a7 c8d7 c6a6 d7e6 f5e6 f8g8",
        "6k1/R7/Q3P3/8/8/8/PPP2PP1/RN2KBN1",
        standingSideCannotMate = true,
    ),

    /** White has a lone king and is on move; black has a king and a rook. */
    BLACK_ROOK_AGAINST_LONE_KING(
        GameVariant.CLASSIC,
        ROOK_AGAINST_LONE_KING,
        "r7/4k3/8/8/8/8/5K2/8",
        standingSideCannotMate = false,
    ),

    /** The same, a king's step later: black is on move against white's lone king. */
    LONE_WHITE_KING(
        GameVariant.CLASSIC,
        "$ROOK_AGAINST_LONE_KING f2e3",
        "r7/4k3/8/8/8/4K3/8/8",
        standingSideCannotMate = true,
    ),

    /** Black has a king and a bishop; white, on move, a king and a queen. */
    BLACK_BISHOP_AGAINST_QUEEN(
        GameVariant.CLASSIC,
        "e2e4 d7d5 e4d5 d8d5 d1h5 d5a2 h5h7 a2b1 h7g7 h8h2 a1a7 b1c2 a7b7 h2g2 b7b8 c2b2 " +
            "g7g8 g2g1 b8a8 b2d2 e1d2 g1f1 a8c8 e8d7 g8f7 f1c1 h1c1 d7c8 c1c7 c8d8 c7e7 f8e7 " +
            "d2c3 e7h4 c3b4 h4f2",
        "3k4/5Q2/8/8/1K6/8/5b2/8",
        standingSideCannotMate = true,
    ),

    /** Black has a king and a knight; white, on move, a king and a queen. */
    BLACK_KNIGHT_AGAINST_QUEEN(
        GameVariant.CLASSIC,
        "e2e4 d7d5 e4d5 d8d5 d1h5 d5a2 h5h7 a2b1 h7g8 h8h2 a1a7 h2g2 a7b7 b1c2 b7c7 g2g1 " +
            "g8g7 g1f1 e1f1 c2d2 c7e7 e8e7 g7f8 e7f6 f8c8 d2b2 h1h7 b2f2 f1f2 b8a6 h7f7 f6f7 " +
            "c8a8 f7g6 c1g5 g6g5",
        "Q7/8/n7/6k1/8/8/5K2/8",
        standingSideCannotMate = true,
    ),

    /**
     * Black has a king and a knight; white, on move, a king and a rook. A
     * knight cannot mate a lone king, but it can mate a king boxed in by its
     * own rook, so scalachess calls it mating material.
     */
    BLACK_KNIGHT_AGAINST_ROOK(
        GameVariant.CLASSIC,
        "e2e4 d7d5 e4d5 d8d5 d1h5 d5a2 h5h7 a2b1 h7g7 h8h2 a1a7 b1c2 a7b7 c2b2 b7b8 h2g2 " +
            "g7f7 e8f7 b8c8 g2g1 c8c7 b2d2 e1d2 g1f1 c7e7 f8e7 h1f1 e7a3 c1a3 a8a3 f2f3 a3f3 f1f3 f7e8",
        "4k1n1/8/8/8/8/5R2/3K4/8",
        standingSideCannotMate = false,
    ),

    /**
     * Crazyhouse: black's king stands alone on the board, two pawns in hand;
     * white is on move. A side in crazyhouse can always mate -- pieces come
     * back -- so scalachess never calls it short of material.
     */
    CRAZYHOUSE_LONE_KING(
        GameVariant.CRAZY_HOUSE,
        "e2e4 h7h5 d1h5 d7d5 h5d5 f7f5 d5b7 d8d2 c1d2 g7g5 d2g5 h8h2 g5e7 g8f6 b7b8 h2h3 " +
            "e4f5 e8f7 g2h3 a7a6 f1a6 c8b7 a6b7 f6e4 e7f8 a8a3 b8c7 f7g8 b7e4 a3a5 c7a5 g8h8",
        "5B1k/8/8/Q4P2/4B3/7P/PPP2P2/RN2K1NR",
        standingSideCannotMate = false,
    ),

    /** Chess960 from its recorded start: black has a lone king, white is on move. */
    CHESS960_LONE_KING(
        GameVariant.CHESS_960,
        "e2e4 d7d5 e4d5 c8h3 e1e7 d8c8 e7f8 a7a6 f8g8 c7c6 f1a6 c8d7 a6b7 e8e3 b7a8 b8e8 " +
            "g2h3 e3b3 a8c6 d7c7 c2b3 e8f8 g1g7 f8e8 g8h8 h7h5 h8h5 e8e6 d5e6 c7c8 g7f7 c8d8",
        "3k4/5R2/2B1P3/7Q/8/1P5P/PP1P1P1P/NRBK3N",
        standingSideCannotMate = true,
        startFen = "nrbkqbrn/pppppppp/8/8/8/8/PPPPPPPP/NRBKQBRN w KQkq - 0 1",
    ),
    ;

    /** The wrapper's board at the end of the game. */
    fun board(): LichessGame =
        start().also { board ->
            plies().forEach { board.move(square(it.from), square(it.to)) }
        }

    /** The game's plies as move rows record them, the SAN and piece read off the wrapper's board. */
    fun plies(): List<Ply> {
        val board = start()

        return ucis.split(" ").map { uci ->
            val from = uci.substring(0, 2)
            val to = uci.substring(2, 4)
            val piece = board.getPieceAt(square(from)).orElseThrow { IllegalStateException("$name: no piece on $from") }

            board.move(square(from), square(to))

            Ply(from, to, piece, board.lastMoveSan.orElseThrow(), uci)
        }
    }

    private fun start(): LichessGame =
        if (startFen != null) {
            LichessGame.create(WRAPPER_NAMES.getValue(variant), startFen)
        } else {
            LichessGame.create(WRAPPER_NAMES.getValue(variant))
        }

    private fun square(key: String): Int = LichessGame.getSquareFromKey(key).asInt

    /** A ply as its move row records it. */
    data class Ply(
        val from: String,
        val to: String,
        val piece: Char,
        val san: String,
        val uci: String,
    )

    private companion object {
        val WRAPPER_NAMES =
            mapOf(
                GameVariant.CLASSIC to "standard",
                GameVariant.CRAZY_HOUSE to "crazyhouse",
                GameVariant.CHESS_960 to "chess960",
            )
    }
}

/** Down to black's king and rook against white's lone king, white on move. */
private const val ROOK_AGAINST_LONE_KING =
    "e2e4 d7d5 e4d5 d8d5 d1h5 d5a2 h5h7 a2b2 h7g8 h8h2 a1a7 h2g2 a7b7 g2g1 b7b8 b2b1 " +
        "g8g7 b1c2 g7f7 e8f7 b8c8 g1h1 c8c7 h1f1 e1f1 c2d2 c7e7 f8e7 c1a3 d2f2 f1f2 f7f6 a3e7 f6e7"
