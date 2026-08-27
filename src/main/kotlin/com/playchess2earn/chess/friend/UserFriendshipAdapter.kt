package com.playchess2earn.chess.friend

import com.playchess2earn.chess.user.UserFriendshipProvider
import org.springframework.stereotype.Component


/**
 * Answers the `user` module's friendship question from the friendship edges, so
 * `user` stays free of a dependency on `friend` (inverting a module cycle).
 *
 * A pending request is not a friendship: the edge exists, and until it is
 * accepted it grants nothing.
 */
@Component
class UserFriendshipAdapter(
    private val friendRepository: FriendRepository,
) : UserFriendshipProvider {
    override fun areFriends(
        a: Long,
        b: Long,
    ): Boolean = a != b && friendRepository.findEdge(a, b)?.status == FriendshipStatus.ACCEPTED
}
