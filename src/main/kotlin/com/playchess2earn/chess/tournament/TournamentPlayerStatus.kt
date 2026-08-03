package com.playchess2earn.chess.tournament

/**
 * A registered player's standing inside one tournament.
 *
 * [REGISTERED] is in the pairing pool. [PAUSED] is still registered and still
 * scored, but temporarily out of the pool — the arena's "take a break" state,
 * which a player needs when a real game runs long or they step away. [WITHDRAWN]
 * left for good; their points stay on the board (games already played happened)
 * but they are never paired again.
 */
enum class TournamentPlayerStatus {
    REGISTERED,
    PAUSED,
    WITHDRAWN,
    ;

    /** Whether the arena tick may pair this player. */
    val isPairable: Boolean
        get() = this == REGISTERED
}
