package com.playchess2earn.chess.game


/**
 * Computes a game's "engaged play time" from its move timestamps.
 *
 * Each [GameMove.time] is an absolute wall-clock timestamp (`currentTimeMillis`)
 * recorded for every move, including unlimited/correspondence games — so this
 * measures real elapsed time and does NOT depend on the clock budget, which is
 * meaningless for unlimited games. The per-move delta is clamped to
 * [PER_MOVE_CAP_MS] so a player thinking overnight in a correspondence game (or
 * a long gap between rematch rounds) doesn't inflate the total; fast games are
 * unaffected because their deltas are far below the cap.
 */
object GameDuration {
    /** Upper bound on a single move's contribution (5 minutes). */
    const val PER_MOVE_CAP_MS = 5L * 60L * 1000L

    /**
     * Sum of capped elapsed time between consecutive moves across all rounds.
     * The first move contributes nothing (the pre-first-move gap is lobby/setup
     * idle). Returns 0 for games with fewer than two moves.
     */
    fun engagedDurationMs(moves: List<GameMove>, capMs: Long = PER_MOVE_CAP_MS): Long =
        moves
            .sortedWith(compareBy({ it.roundNumber }, { it.number }))
            .zipWithNext { previous, next -> (next.time - previous.time).coerceIn(0L, capMs) }
            .sum()
}
