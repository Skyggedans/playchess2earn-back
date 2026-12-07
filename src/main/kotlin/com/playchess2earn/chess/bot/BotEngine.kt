package com.playchess2earn.chess.bot

import com.playchess2earn.chess.analysis.AnalysisEngineClient
import com.playchess2earn.chess.analysis.AnalyzePositionRequest
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.scalachesswrapper.LichessGame
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import kotlin.random.Random

/** A move as a bot plays it: the squares, the UCI, and the piece a pawn becomes. */
data class BotMove(
    val from: String,
    val to: String,
    val uci: String,
    val promotion: Char?,
)

/**
 * Where a bot's move comes from (EG-882): the pooled analysis engine, asked
 * at the level's skill, depth and time, and checked against the board before
 * it is played.
 *
 * The game must never stall on the engine. An error, a timeout, an engine
 * that is not configured, no move, or a move the board refuses all give way
 * to a random legal move — a weak move, but a move.
 */
@Component
class BotEngine(
    private val client: AnalysisEngineClient,
    private val lichessMapper: LichessMapper,
    private val random: Random,
) {
    @Autowired
    constructor(
        client: AnalysisEngineClient,
        lichessMapper: LichessMapper,
    ) : this(client, lichessMapper, Random.Default)

    fun chooseMove(
        fen: String,
        variant: GameVariant,
        level: BotLevel,
    ): BotMove {
        val board = LichessGame.create(lichessMapper.mapToLichessVariant(variant), fen)
        val suggested =
            runCatching {
                client
                    .analyze(
                        AnalyzePositionRequest(
                            fen = fen,
                            variant = engineVariant(variant),
                            moveTimeMs = level.moveTimeMs,
                            skillLevel = level.skillLevel,
                            depth = level.depth,
                        ),
                    ).bestMove
            }.onFailure { log.warn("Bot engine move failed for {}: {}; playing a random legal move", level, it.message) }
                .getOrNull()

        return suggested?.let { playable(board, it) } ?: randomMove(board)
    }

    /**
     * [uci] as the board accepts it, or null. The engine writes a castle as the
     * king's two-square step; the board may know it as the king taking its own
     * rook, so that spelling is tried too.
     */
    private fun playable(
        board: LichessGame,
        uci: String,
    ): BotMove? {
        val move = parse(uci) ?: return null
        val candidates = listOfNotNull(move, CASTLES[move.uci]?.let { parse(it) })

        return candidates.firstOrNull { isLegal(board, it) }.also {
            if (it == null) log.warn("Bot engine suggested {}, which the board refuses; playing a random legal move", uci)
        }
    }

    private fun randomMove(board: LichessGame): BotMove {
        val legal = board.legalMovesUci.mapNotNull { parse(it) }.filter { isLegal(board, it) }

        return legal.randomOrNull(random) ?: throw IllegalStateException("No legal move on the board")
    }

    private fun isLegal(
        board: LichessGame,
        move: BotMove,
    ): Boolean {
        val from = LichessGame.getSquareFromKey(move.from)
        val to = LichessGame.getSquareFromKey(move.to)

        if (from.isEmpty || to.isEmpty) return false

        return move.promotion?.let { board.isMoveLegal(from.asInt, to.asInt, it) } ?: board.isMoveLegal(from.asInt, to.asInt)
    }

    private fun parse(uci: String): BotMove? {
        if (uci.length !in 4..5) return null

        return BotMove(
            from = uci.substring(0, 2),
            to = uci.substring(2, 4),
            uci = uci,
            promotion = uci.getOrNull(4)?.lowercaseChar(),
        )
    }

    /** The engine's own variant names, as `AnalysisService` maps them; the bots play only these two. */
    private fun engineVariant(variant: GameVariant): String =
        when (variant) {
            GameVariant.CLASSIC -> "chess"
            GameVariant.ANTICHESS -> "antichess"
            else -> throw IllegalArgumentException("The bots do not play $variant")
        }

    private companion object {
        private val log = LoggerFactory.getLogger(BotEngine::class.java)

        /** A castle as the king's step, and as the king onto its rook. */
        val CASTLES =
            mapOf(
                "e1g1" to "e1h1",
                "e1c1" to "e1a1",
                "e8g8" to "e8h8",
                "e8c8" to "e8a8",
            )
    }
}
