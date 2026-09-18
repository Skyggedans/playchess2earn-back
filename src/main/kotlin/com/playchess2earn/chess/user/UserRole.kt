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
}
