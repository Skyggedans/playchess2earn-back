package com.playchess2earn.chess.puzzle

/**
 * How one served puzzle ended for one participant.
 *
 * [PENDING] is the only state that accepts a move — every submit asserts it,
 * which is what makes a replayed or duplicated request a no-op rather than a
 * second score.
 */
enum class PuzzleAttemptResult {
    PENDING,
    SOLVED,
    FAILED,
    TIMED_OUT,
    SKIPPED,
}
