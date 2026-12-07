package com.playchess2earn.chess.user

enum class UserRole {
    ANONYMOUS,
    USER,
    MODERATOR,
    ADMIN,

    /**
     * An account the platform runs for itself — the deploy canary's two
     * players. Always alongside [USER] (the STOMP rules grant SUBSCRIBE and
     * SEND to that authority); the marker keeps such accounts out of the
     * public lists, lets them play only each other, and lets them through the
     * maintenance wall. Provisioned from `SERVICE_ACCOUNTS` at boot.
     */
    SERVICE,

    /**
     * A computer opponent the platform runs (EG-882): `bot_rookie`,
     * `bot_knight`, `bot_master`. Always alongside [USER]. A bot plays free,
     * unrated games only, never sits in the players catalog or a leaderboard,
     * and is flagged as a bot on every payload that names it — unlike
     * [SERVICE], its games are public and count on the Watch page. There is
     * no password and no provider, so nobody can sign in as one.
     */
    BOT,
}
