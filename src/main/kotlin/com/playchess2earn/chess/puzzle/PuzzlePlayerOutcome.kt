package com.playchess2earn.chess.puzzle

/**
 * How one participant's session ended.
 *
 * [PLACED] covers the ranked fields (race, tournament), where finishing in the
 * prize positions is the win condition rather than beating one opponent.
 * [FORFEITED] is a player who walked away from a running session — their stake
 * is settled into the pot; [REFUNDED] is one whose session never started.
 */
enum class PuzzlePlayerOutcome {
    PENDING,
    WON,
    LOST,
    CASHED_OUT,
    PLACED,
    FORFEITED,
    REFUNDED,
    ;

    /** Whether this outcome pays the participant anything. */
    val isPaying: Boolean
        get() = this == WON || this == CASHED_OUT || this == PLACED
}
