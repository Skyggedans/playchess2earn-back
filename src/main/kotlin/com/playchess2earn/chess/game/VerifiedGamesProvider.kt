package com.playchess2earn.chess.game

/**
 * How many distinct games the fair-play detector actually scored today.
 *
 * The port lives here rather than in `fairplay` for the reason
 * [com.playchess2earn.chess.user.UserGameStatsProvider] lives in `user`:
 * `fairplay -> game` already exists (a report carries a [GameSide]), so `game`
 * reaching the other way would close a cycle. The adapter is in `fairplay`,
 * which already depends on us, and the edge keeps pointing the way it did.
 *
 * "Today" is the UTC calendar day, the same boundary the settled-games window
 * uses, so two numbers on the same page cannot mean two different days.
 */
interface VerifiedGamesProvider {
    fun verifiedGamesToday(): Long
}
