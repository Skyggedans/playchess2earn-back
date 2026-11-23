package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameConclusionReason
import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.chess.GameVariant
import org.springframework.stereotype.Component
import java.util.Locale
import kotlin.math.abs

/**
 * The one round of one game, written out for the model (EG-794).
 *
 * Shared by the recap and the coach, and the last block of their cached
 * prefix, so it must come out byte for byte the same for the same round:
 * nothing here may depend on the viewer, the language or the clock.
 */
@Component
class GameBriefer(
    private val objectMapper: ObjectMapper,
    private val engineLines: EngineLineSan,
) {
    /**
     * [played] is the round's own row, which carries its seats and result —
     * every rematch swaps the colours (EG-501); a round from before the seats
     * were kept reads the game's.
     */
    fun brief(
        game: Game,
        played: GameRound?,
        analysis: GameAnalysis,
    ): String {
        val variant = game.lobby.variant
        val white = played?.whitePlayerNickname ?: game.whitePlayerNickname ?: "White"
        val black = played?.blackPlayerNickname ?: game.blackPlayerNickname ?: "Black"
        val winner = if (played != null) played.winnerSide else game.winnerSide
        val status = played?.status ?: game.status
        val reason = if (played != null) played.conclusionReason else game.conclusionReason
        val moves = analysis.movesJson?.let { objectMapper.readValue<List<GameMoveAnalysis>>(it) } ?: emptyList()
        val startFen = played?.startFen ?: engineLines.startFen(variant)

        return buildString {
            appendLine("<game>")
            appendLine("Variant: ${VariantObjective.nameOf(variant)}")
            appendLine("Objective and rules: ${VariantObjective.rulesOf(variant)}")
            appendLine("White: $white. Black: $black.")
            appendLine("Result: ${result(winner, status, white, black)}")
            appendLine("How it ended: ${ending(variant, reason, status)}")
            appendLine(
                "Engine accuracy: White ${percent(analysis.whiteAccuracy)} with ${analysis.whiteInaccuracies ?: 0} " +
                    "inaccuracies, ${analysis.whiteMistakes ?: 0} mistakes and ${analysis.whiteBlunders ?: 0} blunders; " +
                    "Black ${percent(analysis.blackAccuracy)} with ${analysis.blackInaccuracies ?: 0} inaccuracies, " +
                    "${analysis.blackMistakes ?: 0} mistakes and ${analysis.blackBlunders ?: 0} blunders.",
            )
            appendLine("Moves (${moves.size} plies; the evaluation is the engine's after the move):")

            moves.forEachIndexed { index, move ->
                val fenBefore = if (index == 0) startFen else moves[index - 1].fen

                appendLine(line(variant, move, fenBefore, white, black))
            }

            append("</game>")
        }
    }

    /**
     * The one move a question is about (EG-806), for the question's own turn —
     * never the briefing, which must stay the cached prefix. [ply] is 1-based;
     * null when the round has no such ply.
     */
    fun focus(
        game: Game,
        played: GameRound?,
        analysis: GameAnalysis,
        ply: Int,
    ): String? {
        val variant = game.lobby.variant
        val moves = analysis.movesJson?.let { objectMapper.readValue<List<GameMoveAnalysis>>(it) } ?: emptyList()
        val move = moves.getOrNull(ply - 1) ?: return null
        val previous = moves.getOrNull(ply - 2)
        val white = played?.whitePlayerNickname ?: game.whitePlayerNickname ?: "White"
        val black = played?.blackPlayerNickname ?: game.blackPlayerNickname ?: "Black"
        val fenBefore = if (ply == 1) played?.startFen ?: engineLines.startFen(variant) else previous?.fen
        val judgment = move.judgment?.takeIf { it in JUDGMENTS }

        return buildString {
            appendLine("<move>")
            appendLine("Ply $ply: ${head(move, white, black)}")
            appendLine("Position before the move (FEN): ${fenBefore ?: "unknown"}")
            appendLine("Engine evaluation before the move: ${previous?.let { eval(it) } ?: "not given"}; after it: ${eval(move)}")
            appendLine(
                if (judgment != null) {
                    "Judgment: ${judgment.uppercase(Locale.ROOT)}, losing ${move.cpLoss} centipawns."
                } else {
                    "Judgment: none (not an inaccuracy, mistake or blunder)."
                },
            )
            appendLine(better(variant, move, fenBefore))
            append("</move>")
        }
    }

    private fun head(
        move: GameMoveAnalysis,
        white: String,
        black: String,
    ): String {
        val isBlack = move.side == "black"
        val number = (move.ply + 1) / 2
        val played = move.san ?: move.uci?.let { "$it (UCI)" } ?: "?"
        val mover = if (isBlack) "Black, $black" else "White, $white"

        return "$number${if (isBlack) "..." else "."} $played ($mover)"
    }

    private fun line(
        variant: GameVariant,
        move: GameMoveAnalysis,
        fenBefore: String?,
        white: String,
        black: String,
    ): String {
        val head = "${head(move, white, black)} — eval ${eval(move)}"
        val judgment = move.judgment?.takeIf { it in JUDGMENTS } ?: return head

        return "$head — ${judgment.uppercase(Locale.ROOT)}, losing ${move.cpLoss} centipawns. ${better(variant, move, fenBefore)}"
    }

    /**
     * The engine's move instead, and its line, in SAN when the position before
     * the ply can be rebuilt and the line replayed on it; in UCI, said so,
     * otherwise.
     */
    private fun better(
        variant: GameVariant,
        move: GameMoveAnalysis,
        fenBefore: String?,
    ): String {
        val line = move.pv?.takeIf { it.isNotEmpty() } ?: listOfNotNull(move.bestMove)

        if (line.isEmpty()) return "The engine gave no better move."

        val san = fenBefore?.let { engineLines.toSan(variant, it, line) }

        return if (san != null) {
            "Engine's better move: ${san.first()}; engine line: ${san.joinToString(" ")}."
        } else {
            "Engine's better move (UCI): ${line.first()}; engine line (UCI): ${line.joinToString(" ")}."
        }
    }

    private fun eval(move: GameMoveAnalysis): String {
        val mate = move.mate
        val cp = move.cp

        return when {
            mate != null && mate > 0 -> "White forces a win in $mate"
            mate != null && mate < 0 -> "Black forces a win in ${abs(mate)}"
            mate != null -> "the game is decided"
            cp != null -> String.format(Locale.ROOT, "%+.2f", cp / CENTIPAWNS_PER_PAWN)
            else -> "unknown"
        }
    }

    private fun result(
        winner: GameSide?,
        status: GameStatus,
        white: String,
        black: String,
    ): String =
        when {
            winner == GameSide.WHITE -> "$white (White) won."
            winner == GameSide.BLACK -> "$black (Black) won."
            status == GameStatus.DRAW -> "Draw."
            else -> "No winner: the round was voided or aborted."
        }

    private fun ending(
        variant: GameVariant,
        reason: GameConclusionReason?,
        status: GameStatus,
    ): String =
        when (reason) {
            GameConclusionReason.CHECKMATE -> {
                if (VariantObjective.winsByMateOnly(variant)) {
                    "checkmate."
                } else {
                    "the winner met the variant's own winning condition (see the objective). The server records every " +
                        "such win as \"checkmate\"; do not call it a checkmate unless the variant has one and it was."
                }
            }

            GameConclusionReason.RESIGNATION -> {
                "resignation."
            }

            GameConclusionReason.TIMEOUT -> {
                "the loser ran out of time."
            }

            GameConclusionReason.DISCONNECT -> {
                "the loser stayed disconnected past the grace window."
            }

            GameConclusionReason.AGREEMENT -> {
                "the players agreed a draw."
            }

            GameConclusionReason.STALEMATE -> {
                "stalemate."
            }

            GameConclusionReason.FIFTY_MOVE -> {
                "the fifty-move rule."
            }

            GameConclusionReason.INSUFFICIENT_MATERIAL -> {
                "neither side had the material to win."
            }

            GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL -> {
                "a flag fell against a side that could not have won anyway, so it is a draw."
            }

            GameConclusionReason.ABORTED -> {
                "the game was aborted."
            }

            GameConclusionReason.NO_FIRST_MOVE -> {
                "a first move was not made in time."
            }

            GameConclusionReason.CAPTURE_LOST -> {
                "a required camera, microphone or screen share stayed down."
            }

            null -> {
                "not recorded (the game ended as ${status.name.lowercase(Locale.ROOT)})."
            }
        }

    private fun percent(value: Double?): String = value?.let { String.format(Locale.ROOT, "%.1f%%", it) } ?: "unknown"

    private companion object {
        const val CENTIPAWNS_PER_PAWN = 100.0

        /** The engine's judgments, as `"inaccuracy" | "mistake" | "blunder"`. */
        val JUDGMENTS = setOf("inaccuracy", "mistake", "blunder")
    }
}
