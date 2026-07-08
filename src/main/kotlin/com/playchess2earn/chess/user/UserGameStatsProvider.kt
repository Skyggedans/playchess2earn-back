package com.playchess2earn.chess.user


/** Profile game aggregates overlaid onto a user's DTO. */
data class UserGameStats(
    val timePlayedMs: Long,
    val gamesCompleted: Int,
    val gamesStarted: Int,
) {
    companion object {
        /** For users with no id / no games yet. */
        val EMPTY = UserGameStats(timePlayedMs = 0, gamesCompleted = 0, gamesStarted = 0)
    }
}

/**
 * Supplies a user's profile game statistics. The game history lives in the
 * `game` module; this port lets the foundational `user` module read the
 * aggregates without depending on `game` (the implementing adapter lives in
 * `game`, which already depends on `user`, so the edge points the right way).
 */
interface UserGameStatsProvider {
    fun statsFor(userId: Long): UserGameStats
}
