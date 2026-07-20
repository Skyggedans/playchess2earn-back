package com.playchess2earn.chess.trophy


/**
 * Why a trophy cannot be earned right now. An enum rather than a reason string
 * so the client can translate it; `null` means the trophy is live.
 */
enum class TrophyLock {
    /** The feature it measures does not exist yet (tournaments, the wallet). */
    COMING_SOON,

    /** Only moderators can make progress on it. */
    MODERATOR_ONLY,
}
