package com.playchess2earn.chess.trophy


/**
 * How prestigious a trophy is. Drives the medal's colour, glow and sparkle on
 * the client; it is a property of the trophy itself, not of a player's progress.
 */
enum class TrophyRarity {
    COMMON,
    RARE,
    EPIC,
    LEGENDARY,
}
