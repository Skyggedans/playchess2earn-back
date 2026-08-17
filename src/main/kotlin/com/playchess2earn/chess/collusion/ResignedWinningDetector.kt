package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import org.springframework.stereotype.Component

/** Why a round could not be judged, or what was found. */
enum class ResignedWinningReason {
    /** The whole check is dormant without the engine. */
    ANALYSIS_OFF,

    /** The round's final position was never evaluated. Never read as "equal". */
    NO_EVAL,

    /** No FEN, so the side to move is unknown and the sign cannot be resolved. */
    NO_FEN,

    /** Nobody is recorded as having chosen to end it, so nobody can be named. */
    NO_CONCEDER,

    /** Too early for the evaluation to mean anything, and a rage-quit is not collusion. */
    TOO_SHORT,

    /** Ended some other way — checkmate, timeout, forfeit. */
    NOT_A_CONCESSION,

    /** Judged, and the conceding side was not winning. */
    NOT_WINNING,
}

/**
 * One round's verdict. [flagged] is only ever true when the loser was genuinely
 * ahead; everything else carries the [reason] it could not say so.
 */
data class ResignedWinningOutcome(
    val flagged: Boolean,
    val reason: ResignedWinningReason?,
    /** Advantage held by the player who gave the game up, in centipawns, White-agnostic. */
    val concederCp: Int?,
    val concederMate: Int?,
    /** True for an agreed draw rather than a resignation — a weaker claim, see below. */
    val isAgreedDraw: Boolean,
    /** Who chose to end it, when that is recorded. */
    val concludedBy: String?,
)

/**
 * Flags a player who resigned — or agreed a draw — from a position they were
 * winning.
 *
 * The cheapest signal in the whole collusion set and the closest thing to a
 * smoking gun: nobody gives up a game while a piece ahead by accident. It needs
 * no window, no aggregation and no baseline.
 *
 * ## The sign convention, which is the only hard part
 *
 * `game_rounds.evaluation_cp` is **side-to-move relative** — the raw UCI number,
 * written through unflipped by `AnalysisService`. That is *not* the convention
 * used by `game_analyses.moves_json`, which the Rust engine flips into White's
 * frame before serialising. Two columns, two conventions, one feature: reading
 * the wrong one silently inverts every verdict.
 *
 * The side to move is taken **from the FEN**, never from `currentSide`:
 * `declareDraw` nulls that field while `resign` leaves it set, so it is present
 * for exactly the half of this check that needs it least.
 *
 * ## Why the draw half is weaker
 *
 * A resignation names one person. An agreed draw only names one now that
 * `concludedBy` exists, and before that column it named nobody at all — every
 * historical DRAW row is indistinguishable from a stalemate. So a drawn game is
 * reported, but it is a lead rather than evidence, and it never stands alone.
 */
@Component
class ResignedWinningDetector(
    private val properties: CollusionProperties,
) {
    /**
     * [conceder] is supplied by the caller rather than derived here.
     *
     * A resignation's conceder is the loser, which this class could work out —
     * but an agreed draw has no loser at all (`winnerSide` is null), so it can
     * only be resolved by matching `concludedBy` against the two nicknames, and
     * this class deliberately knows nothing about who is playing. Splitting it
     * that way keeps the sign convention in one place and identity in another.
     */
    fun evaluate(
        status: GameStatus,
        fen: String?,
        evaluationCp: Int?,
        evaluationMate: Int?,
        conceder: GameSide?,
        halfMoves: Int,
        concludedBy: String?,
        isAnalysisEnabled: Boolean,
    ): ResignedWinningOutcome {
        val config = properties.resign
        val isAgreedDraw = status == GameStatus.DRAW

        if (status != GameStatus.RESIGN && !isAgreedDraw) {
            return outcome(ResignedWinningReason.NOT_A_CONCESSION, isAgreedDraw, concludedBy)
        }

        if (!isAnalysisEnabled) {
            return outcome(ResignedWinningReason.ANALYSIS_OFF, isAgreedDraw, concludedBy)
        }

        if (halfMoves < config.minPlies) {
            return outcome(ResignedWinningReason.TOO_SHORT, isAgreedDraw, concludedBy)
        }

        // Absent, not zero. The live evaluation is best-effort and asynchronous;
        // treating a missing one as "equal position" would quietly clear exactly
        // the rounds nothing is known about.
        if (evaluationCp == null && evaluationMate == null) {
            return outcome(ResignedWinningReason.NO_EVAL, isAgreedDraw, concludedBy)
        }

        val isWhiteToMove =
            whiteToMove(fen)
                ?: return outcome(ResignedWinningReason.NO_FEN, isAgreedDraw, concludedBy)

        // Nobody to accuse — an agreed draw with no recorded proposer, which is
        // every stalemate and every draw from before `concluded_by` existed.
        if (conceder == null) {
            return outcome(ResignedWinningReason.NO_CONCEDER, isAgreedDraw, concludedBy)
        }

        val concederCp = evaluationCp?.let { fromConceder(it, isWhiteToMove, conceder) }
        val concederMate = evaluationMate?.let { fromConceder(it, isWhiteToMove, conceder) }

        // A forced mate in the conceder's favour is decisive on its own; the
        // centipawn threshold is a whole piece rather than an edge, because the
        // live evaluation is a 150ms search and only its verdict on *who is
        // better* is trustworthy at that depth.
        val isWinning =
            (concederMate != null && concederMate > 0) ||
                (concederCp != null && concederCp >= config.minWinningCp)

        return ResignedWinningOutcome(
            flagged = isWinning,
            reason = if (isWinning) null else ResignedWinningReason.NOT_WINNING,
            concederCp = concederCp,
            concederMate = concederMate,
            isAgreedDraw = isAgreedDraw,
            concludedBy = concludedBy,
        )
    }

    /** Flips a side-to-move evaluation into the conceding player's frame. */
    private fun fromConceder(
        value: Int,
        isWhiteToMove: Boolean,
        conceder: GameSide,
    ): Int {
        val whiteFrame = if (isWhiteToMove) value else -value

        return if (conceder == GameSide.WHITE) whiteFrame else -whiteFrame
    }

    /** FEN field 2 is the side to move, and it is always present in a real FEN. */
    private fun whiteToMove(fen: String?): Boolean? =
        when (fen?.trim()?.split(' ')?.getOrNull(1)) {
            "w" -> true
            "b" -> false
            else -> null
        }

    private fun outcome(
        reason: ResignedWinningReason,
        isAgreedDraw: Boolean,
        concludedBy: String?,
    ) = ResignedWinningOutcome(
        flagged = false,
        reason = reason,
        concederCp = null,
        concederMate = null,
        isAgreedDraw = isAgreedDraw,
        concludedBy = concludedBy,
    )
}
