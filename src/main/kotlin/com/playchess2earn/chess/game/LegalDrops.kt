package com.playchess2earn.chess.game

import com.playchess2earn.scalachesswrapper.LichessGame

private const val FILES = "abcdefgh"
private const val BACK_RANKS = "18"

/**
 * How many drops the side to move may play — none on a board with nothing in
 * hand, which is every board outside crazyhouse.
 *
 * The wrapper lists board moves only ([LichessGame.getLegalMovesUci] never
 * names a drop), so the candidates are read off the FEN: every role in the
 * mover's hand on every empty square, a pawn kept off the first and last
 * ranks. Out of check each of them is legal — a drop adds a piece and can
 * never uncover the dropper's king. In check, scalachess decides which of
 * them answer it, playing each on a copy of the position: [variant] is the
 * wrapper's name for it, as [LichessMapper.mapToLichessVariant] gives it.
 */
fun LichessGame.legalDropCount(variant: String): Int {
    val fen = this.fen
    val fields = fen.split(' ')
    val segments = fields.first().split('/')
    val hand = segments.getOrNull(8).orEmpty()
    val isWhite = fields.getOrNull(1) == "w"

    val roles =
        hand
            .filter { it.isUpperCase() == isWhite }
            .map { it.lowercaseChar() }
            .toSet()

    if (roles.isEmpty()) return 0

    val empty = emptySquaresOf(segments.take(8))
    val isInCheck = checkSquare().isPresent

    return roles.sumOf { role ->
        empty.count { square ->
            (role != 'p' || square[1] !in BACK_RANKS) &&
                (!isInCheck || isLegalDrop(variant, fen, square, role))
        }
    }
}

/** The empty squares of a FEN's eight ranks, as keys (`e3`), rank 8 first. */
private fun emptySquaresOf(ranks: List<String>): List<String> =
    ranks.flatMapIndexed { index, rank ->
        // `~` marks the piece before it as promoted; it takes no square.
        val files =
            rank
                .filter { it != '~' }
                .flatMap { if (it.isDigit()) List(it.digitToInt()) { null } else listOf(it) }

        files.mapIndexedNotNull { file, piece ->
            if (piece == null) "${FILES[file]}${8 - index}" else null
        }
    }

private fun isLegalDrop(
    variant: String,
    fen: String,
    square: String,
    role: Char,
): Boolean {
    val at = LichessGame.getSquareFromKey(square)

    require(at.isPresent) { "Unknown square '$square'" }

    return try {
        LichessGame.create(variant, fen).drop(at.asInt, role)

        true
    } catch (_: RuntimeException) {
        false
    }
}
