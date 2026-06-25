package com.playchess2earn.chess.friend


/**
 * A friend's coarse presence. ONLINE (an active session) is not tracked yet —
 * a global presence registry is a later phase — so today only PLAYING (in a
 * running game) and OFFLINE are produced.
 */
enum class FriendPresence {
    ONLINE,
    PLAYING,
    OFFLINE,
}
