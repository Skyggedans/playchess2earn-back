package com.playchess2earn.chess.puzzle

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import java.security.SecureRandom
import java.util.random.RandomGenerator

/**
 * How one attempt's position is disguised before it is served (EG-817).
 *
 * The bank is the public Lichess puzzle database, so anybody can index
 * FEN → solution once and answer every paid puzzle instantly without an
 * engine. Mirroring the files and/or flipping the colours gives the same
 * problem a different FEN, and the table stops matching.
 *
 * Every transform is its own inverse and maps legal chess to legal chess,
 * with one exception that [allowedFor] keeps out: a file mirror moves the king
 * to the other wing, where its castling rights no longer mean anything.
 *
 * The whole attempt lives in the transformed frame — the served FEN, the
 * solution the validator compares against, the hint square and the scripted
 * reply — so nothing is ever translated back on the way out.
 */
enum class PuzzleTransform(
    val mirrorsFiles: Boolean,
    val flipsColours: Boolean,
) {
    IDENTITY(mirrorsFiles = false, flipsColours = false),
    MIRROR_FILES(mirrorsFiles = true, flipsColours = false),
    FLIP_COLOURS(mirrorsFiles = false, flipsColours = true),
    MIRROR_AND_FLIP(mirrorsFiles = true, flipsColours = true),
    ;

    /** [fen] in this frame: board, side to move, castling and en passant. */
    fun fen(fen: String): String {
        if (this == IDENTITY) return fen

        val fields = fen.trim().split(' ')
        val board = board(fields[0])
        val side = fields.getOrElse(1) { "w" }
        val castling = fields.getOrElse(2) { "-" }
        val enPassant = fields.getOrElse(3) { "-" }
        val rest = fields.drop(4)

        val transformed =
            listOf(
                board,
                if (flipsColours) flipSide(side) else side,
                castling(castling),
                if (enPassant == "-") enPassant else square(enPassant),
            ) + rest

        return transformed.joinToString(" ")
    }

    /** One UCI move in this frame; a promotion keeps its piece letter. */
    fun uci(uci: String): String {
        if (this == IDENTITY || uci.length < 4) return uci

        return square(uci.substring(0, 2)) + square(uci.substring(2, 4)) + uci.substring(4)
    }

    /** A whole solution line in this frame. */
    fun line(solution: List<String>): List<String> = solution.map(::uci)

    /** One square key, `a1`..`h8`, in this frame. */
    fun square(key: String): String {
        if (key.length != 2) return key

        val file = if (mirrorsFiles) 'a' + ('h' - key[0]) else key[0]
        val rank = if (flipsColours) '1' + ('8' - key[1]) else key[1]

        return "$file$rank"
    }

    private fun board(placement: String): String {
        val ranks = placement.split('/').map(::expand)
        val ordered = if (flipsColours) ranks.reversed() else ranks

        return ordered.joinToString("/") { rank ->
            val mirrored = if (mirrorsFiles) rank.reversed() else rank
            val coloured = if (flipsColours) mirrored.map(::swapCase).joinToString("") else mirrored

            compress(coloured)
        }
    }

    /**
     * Castling rights follow the colours. Only a colour flip changes them —
     * a mirror is never applied while rights stand — and they are written
     * back white first, as a FEN expects.
     */
    private fun castling(rights: String): String {
        if (rights == "-" || !flipsColours) return rights

        val swapped = rights.map(::swapCase)

        return (swapped.filter { it.isUpperCase() } + swapped.filter { it.isLowerCase() }).joinToString("")
    }

    companion object {
        /**
         * The transforms a paid attempt may be served under: never the bank's
         * own frame, never a mirror while either side may still castle, and
         * never one that would hand back the same FEN.
         */
        fun allowedFor(fen: String): List<PuzzleTransform> {
            val castling = fen.trim().split(' ').getOrElse(2) { "-" }

            return entries
                .filter { it != IDENTITY }
                .filter { castling == "-" || !it.mirrorsFiles }
                .filter { it.fen(fen) != fen }
        }

        private fun flipSide(side: String): String = if (side == "b") "w" else "b"

        private fun swapCase(c: Char): Char = if (c.isUpperCase()) c.lowercaseChar() else c.uppercaseChar()

        private fun expand(rank: String): String =
            rank.map { if (it.isDigit()) ".".repeat(it.digitToInt()) else it.toString() }.joinToString("")

        private fun compress(rank: String): String {
            val out = StringBuilder()
            var empty = 0

            rank.forEach { c ->
                if (c == '.') {
                    empty += 1
                } else {
                    if (empty > 0) out.append(empty)
                    empty = 0
                    out.append(c)
                }
            }

            if (empty > 0) out.append(empty)

            return out.toString()
        }
    }
}

/**
 * Draws the transform an attempt is served under.
 *
 * A secure source, not `Random`: a predictable draw would let a client compute
 * the frame and undo it, which is the lookup table back again.
 */
@Component
class PuzzleTransformPicker(
    private val random: RandomGenerator,
) {
    @Autowired
    constructor() : this(SecureRandom())

    /**
     * The free daily puzzle stays in the bank's frame — its solution is public
     * there anyway, and nothing is paid on it. Every paid mode is disguised.
     */
    fun pick(
        mode: PuzzleMode,
        fen: String,
    ): PuzzleTransform {
        if (!mode.isPaid) return PuzzleTransform.IDENTITY

        val allowed = PuzzleTransform.allowedFor(fen)

        if (allowed.isEmpty()) return PuzzleTransform.IDENTITY

        return allowed[random.nextInt(allowed.size)]
    }
}

/** The position this attempt was served, in its own frame. */
val PuzzleAttempt.servedFen: String
    get() = transform.fen(puzzle.fen)

/** The solution line in this attempt's frame; read only by the move and hint paths. */
val PuzzleAttempt.servedSolution: List<String>
    get() = transform.line(puzzle.solution)
