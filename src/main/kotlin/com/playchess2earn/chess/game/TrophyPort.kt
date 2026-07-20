package com.playchess2earn.chess.game


/**
 * Records that a game outcome may have moved a player's trophies. The
 * implementing adapter lives in the `trophy` module (which already depends on
 * `game`), so `game` stays free of a dependency on `trophy` — the edge points
 * the right way and no Spring Modulith cycle forms.
 */
interface TrophyPort {
    /**
     * A player finished a game. Marks their trophies for recomputation rather
     * than recomputing here: the measurements scan the player's whole history
     * and have no business inside the game transaction.
     */
    fun recordGameFinished(userId: Long)
}
