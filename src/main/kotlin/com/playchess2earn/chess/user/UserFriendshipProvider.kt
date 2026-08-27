package com.playchess2earn.chess.user


/**
 * Answers whether two accounts are friends. Friendships live in the `friend`
 * module; this port lets the foundational `user` module read one without
 * depending on `friend` (the implementing adapter lives in `friend`, which
 * already depends on `user`).
 *
 * `user` needs this only to resolve the FRIENDS audience policy — the default
 * for online visibility — on a profile somebody else is reading.
 */
interface UserFriendshipProvider {
    fun areFriends(a: Long, b: Long): Boolean
}
