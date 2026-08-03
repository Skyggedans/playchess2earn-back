package com.playchess2earn.chess.tournament

/**
 * Who can find a tournament.
 *
 * [PRIVATE] hides it from the lobby schedule and requires the invite token to
 * join. The tournament page itself stays readable by anyone holding the link —
 * hiding the standings from spectators would break sharing a running event
 * without buying any real secrecy.
 */
enum class TournamentVisibility {
    PUBLIC,
    PRIVATE,
}
