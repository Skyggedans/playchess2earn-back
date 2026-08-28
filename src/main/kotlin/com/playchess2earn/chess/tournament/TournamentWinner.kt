package com.playchess2earn.chess.tournament


/**
 * Who took a paying place, once the tournament has settled.
 *
 * Carries the id as well as the name: a podium that cannot link to the player
 * it names is a dead end, and the client has no other way to resolve one.
 */
data class TournamentWinner(
    val userId: Long,
    val nickname: String,
)
