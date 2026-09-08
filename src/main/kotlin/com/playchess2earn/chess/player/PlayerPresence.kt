package com.playchess2earn.chess.player

/**
 * A catalog row's coarse presence.
 *
 * PLAYING beats ONLINE: a connected player who is at a board reads as playing,
 * never as both. IDLE is connected but with no STOMP traffic for
 * `presence.idle-after` — it is the absence of activity, so nothing raises an
 * event for it and only a sweep can notice.
 *
 * Purely a wire type: never persisted, never `@Enumerated`, so adding a value
 * here needs no migration.
 */
enum class PlayerPresence {
    ONLINE,
    IDLE,
    PLAYING,
    OFFLINE,
}
