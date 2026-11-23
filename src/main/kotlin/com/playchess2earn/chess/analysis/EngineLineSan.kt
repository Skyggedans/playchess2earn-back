package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.scalachesswrapper.LichessGame
import org.springframework.stereotype.Component

/**
 * Turns the engine's UCI into the SAN a player reads (EG-794).
 *
 * The engine names its best move and line in UCI from the position before a
 * ply. The model is far better at SAN than at square pairs, and a recap that
 * quotes "g8f6" reads as noise, so the line is replayed on a board of the
 * round's own variant and read back move by move.
 */
@Component
class EngineLineSan(
    private val lichessMapper: LichessMapper,
) {
    /**
     * The SAN of [ucis] played in order from [fen], or null when the board
     * refuses any of them — a line from a position this cannot rebuild, a
     * castling spelt the way the board does not read. The caller then gives the
     * UCI, labelled as such.
     */
    fun toSan(
        variant: GameVariant,
        fen: String,
        ucis: List<String>,
    ): List<String>? {
        if (ucis.isEmpty()) return emptyList()

        return try {
            val board = LichessGame.create(lichessMapper.mapToLichessVariant(variant), fen)

            ucis.map { uci ->
                board.playUci(uci)
                board.lastMoveSan.orElseThrow()
            }
        } catch (_: Exception) {
            null
        }
    }

    /** The position a round starts from, when it is the variant's own. */
    fun startFen(variant: GameVariant): String? =
        if (variant == GameVariant.CHESS_960) {
            null
        } else {
            runCatching { LichessGame.create(lichessMapper.mapToLichessVariant(variant)).fen }.getOrNull()
        }

    private fun LichessGame.playUci(uci: String) {
        val dropAt = uci.indexOf(DROP_MARKER)

        if (dropAt > 0) {
            drop(square(uci.substring(dropAt + 1)), uci[dropAt - 1].lowercaseChar())

            return
        }

        require(uci.length >= MOVE_LENGTH) { "Not a UCI move: $uci" }

        val from = square(uci.substring(0, 2))
        val to = square(uci.substring(2, MOVE_LENGTH))
        val promotion = uci.getOrNull(MOVE_LENGTH)

        if (promotion == null) {
            move(from, to)
        } else {
            move(from, to, promotion.lowercaseChar())
        }
    }

    private fun square(key: String): Int {
        val square = LichessGame.getSquareFromKey(key)

        require(square.isPresent) { "Unknown square '$key'" }

        return square.asInt
    }

    private companion object {
        const val DROP_MARKER = '@'
        const val MOVE_LENGTH = 4
    }
}
