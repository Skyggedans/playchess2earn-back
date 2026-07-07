package com.playchess2earn.chess.friend


/**
 * A friend's coarse presence, gated by the friend's `onlineVisibility`: ONLINE
 * (a live STOMP session, from the Redis presence registry), PLAYING (in a
 * running game), or OFFLINE — the last also covers a friend who has hidden their
 * online status from the viewer.
 */
enum class FriendPresence {
    ONLINE,
    PLAYING,
    OFFLINE,
}
