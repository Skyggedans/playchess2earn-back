package com.playchess2earn.chess.player.dto

/**
 * Headline counts for the players header and the lobby's live strip.
 *
 * [online] is exactly what the Online status filter lists for this viewer —
 * on the site and not at a board, active or idle, and visible to them under
 * each player's `onlineVisibility`, the viewer themself included — so the
 * number and the list can never disagree (EG-802). A guest gets the publicly
 * visible set. [gamesPlaying] is the boards in progress right now, the Watch
 * hub's own count; [lobbyOpen] is the public lobby games waiting for an
 * opponent, which is what the lobby lists.
 */
data class PlayersStatsDto(
    val total: Long,
    val online: Int,
    val gamesPlaying: Long,
    val lobbyOpen: Long,
)
