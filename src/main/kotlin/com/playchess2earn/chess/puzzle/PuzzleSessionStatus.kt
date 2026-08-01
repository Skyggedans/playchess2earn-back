package com.playchess2earn.chess.puzzle

/**
 * Lifecycle of a puzzle session.
 *
 * Solo modes open straight in [RUNNING]. Matched modes open in [MATCHING], reach
 * [COUNTDOWN] once the seats are filled, then [RUNNING]. [FINISHED] means play is
 * over and the result is known; [SETTLED] means the money has moved (and is the
 * terminal state for a paid session — free sessions settle trivially).
 *
 * [CANCELED] is a session that never started (match timeout, player left before
 * the start) and [ABANDONED] one that started and was walked away from. Both
 * refund escrow.
 */
enum class PuzzleSessionStatus {
    MATCHING,
    COUNTDOWN,
    RUNNING,
    FINISHED,
    SETTLED,
    CANCELED,
    ABANDONED,
    ;

    /** Whether the session can still take moves. */
    val isLive: Boolean
        get() = this == MATCHING || this == COUNTDOWN || this == RUNNING

    /** Whether escrow must be refunded rather than settled into a pot. */
    val isRefundable: Boolean
        get() = this == CANCELED || this == ABANDONED
}
