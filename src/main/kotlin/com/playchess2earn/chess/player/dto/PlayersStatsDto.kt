package com.playchess2earn.chess.player.dto


/**
 * Headline leaderboard counts. [online] is how many users are connected right now
 * (live STOMP presence), matching the "Online now" hero cell.
 */
data class PlayersStatsDto(
    val total: Long,
    val online: Int,
)
