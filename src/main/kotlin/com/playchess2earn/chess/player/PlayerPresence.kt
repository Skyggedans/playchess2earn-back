package com.playchess2earn.chess.player


/**
 * A leaderboard player's coarse presence. ONLINE is not produced yet (no global
 * presence registry); today only PLAYING (in an in-progress game) and OFFLINE
 * appear.
 */
enum class PlayerPresence {
    ONLINE, PLAYING, OFFLINE
}
