package com.playchess2earn.chess.shared.maintenance

import java.math.BigDecimal


/**
 * The caller's own live game, frozen as it stood when the platform went down.
 *
 * [viewerSide] is a plain string rather than `GameSide` because that enum
 * belongs to the `game` module, and this port exists precisely so that `shared`
 * never imports it.
 */
data class PausedGameSnapshot(
    val gameId: String,
    val opponentNickname: String?,
    val fen: String?,
    /** Full move number, for "paused at move 14". */
    val moveNumber: Int?,
    val whiteClockSeconds: Int?,
    val blackClockSeconds: Int?,
    /** The stake sitting in escrow, or null for a casual game. */
    val stakeUsd: BigDecimal?,
    /** `"WHITE"` or `"BLACK"` — which way to orient the board. */
    val viewerSide: String?,
)

/**
 * The one thing the maintenance wall needs from the rest of the application:
 * "does this player have a game frozen mid-flight, and what did it look like?"
 *
 * Declared in `shared` for the reason spelled out on
 * [com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort] — the wall
 * must not drag a `shared` → `game` edge into existence, and `game` already
 * depends on `shared`. The adapter lives in `game`.
 */
interface PausedGamePort {
    /** Null when the player has nothing running. */
    fun pausedGameOf(userId: Long): PausedGameSnapshot?
}
