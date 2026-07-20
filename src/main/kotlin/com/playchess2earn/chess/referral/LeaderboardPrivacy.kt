package com.playchess2earn.chess.referral


/**
 * How a referrer appears on the monthly referrer leaderboard. Defaults to
 * [HIDDEN] — the ranking is opt-in, and opting in lands on [ANON]; showing your
 * name is a second, separate choice.
 */
enum class LeaderboardPrivacy {
    /** Ranked, username and region shown. */
    OPTED,

    /** Ranked, but shown as "Anonymous player" with the country only. */
    ANON,

    /** Not on the leaderboard at all; the ranks below close up. */
    HIDDEN,
}
