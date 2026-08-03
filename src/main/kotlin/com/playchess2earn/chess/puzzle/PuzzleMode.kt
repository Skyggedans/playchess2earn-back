package com.playchess2earn.chess.puzzle

/**
 * How a puzzle session is played and paid for.
 *
 * [FREE] is the only unstaked mode. The rest escrow a stake and settle a pot;
 * [RUSH] is solo, [DUEL], [RACE] and [TOURNAMENT] are matched fields.
 *
 * Persisted as a string with no CHECK constraint — this enum is expected to grow
 * and is written exclusively from Kotlin (see `V43__puzzle_sessions.sql`).
 */
enum class PuzzleMode {
    FREE,
    RUSH,
    DUEL,
    RACE,
    TOURNAMENT,
    ;

    /** Whether the mode takes a stake, and so needs escrow and settlement. */
    val isPaid: Boolean
        get() = this != FREE

    /** Whether the mode has to fill more than one seat before it can start. */
    val isMatched: Boolean
        get() = this == DUEL || this == RACE || this == TOURNAMENT
}
