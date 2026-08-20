package com.playchess2earn.chess.shared.geo

/** What a visitor from a given country may do. */
enum class GeoDecision {
    /** Everything, including real-money play. */
    ALLOWED,

    /** Free games and puzzles only — no stakes, no deposits. */
    FREE_PLAY_ONLY,

    /** Nothing. */
    BLOCKED,
}
