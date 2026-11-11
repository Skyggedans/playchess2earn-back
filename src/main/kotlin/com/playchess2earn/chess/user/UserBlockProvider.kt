package com.playchess2earn.chess.user

/**
 * Answers whether one account has blocked another. Blocks live in the `friend`
 * module; this port lets a module that already depends on `user` ask without
 * depending on `friend` (the implementing adapter lives there), as
 * [UserFriendshipProvider] does for friendships.
 */
interface UserBlockProvider {
    /** Whether [blockerId] has blocked [userId]. One way only. */
    fun hasBlocked(
        blockerId: Long,
        userId: Long,
    ): Boolean
}
