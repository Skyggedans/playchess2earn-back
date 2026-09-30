package com.playchess2earn.chess.game

import com.playchess2earn.scalachesswrapper.LichessGame

/**
 * Plays a stored move on this board, the way the server played it.
 *
 * A drop is read off its UCI, `P@e3` — the form every drop row has and no
 * move row ever does — and goes to the board with the role in lower case,
 * the only case the wrapper reads, whichever side dropped. A promotion is
 * the UCI's fifth letter: the row has no column of its own for it.
 *
 * Throws when the board refuses the move or does not know a square; what a
 * round that does not replay means is each caller's to decide.
 */
fun LichessGame.play(row: GameMove) {
    val dropAt = row.uci.indexOf(DROP_MARKER)

    if (dropAt > 0) {
        drop(squareOf(row.uci.substring(dropAt + 1)), row.uci[dropAt - 1].lowercaseChar())

        return
    }

    val promotion = row.uci.getOrNull(PROMOTION_INDEX)
    val from = squareOf(row.fromSquare)
    val to = squareOf(row.toSquare)

    if (promotion == null) {
        move(from, to)
    } else {
        move(from, to, promotion.lowercaseChar())
    }
}

private fun squareOf(key: String?): Int {
    val square = key?.let { LichessGame.getSquareFromKey(it) }

    require(square != null && square.isPresent) { "Unknown square '$key'" }

    return square.asInt
}

private const val DROP_MARKER = '@'
private const val PROMOTION_INDEX = 4
