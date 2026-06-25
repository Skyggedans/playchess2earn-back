package com.playchess2earn.chess.friend

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query


interface FriendRepository : JpaRepository<Friendship, Long> {

    /** The edge between two users in either direction, if any. */
    @Query(
        """
        select f from Friendship f
        where (f.requester.id = :a and f.addressee.id = :b)
           or (f.requester.id = :b and f.addressee.id = :a)
        """
    )
    fun findEdge(a: Long, b: Long): Friendship?

    /** Accepted friendships involving [userId] (either side). */
    @Query(
        """
        select f from Friendship f
        where f.status = com.playchess2earn.chess.friend.FriendshipStatus.ACCEPTED
          and (f.requester.id = :userId or f.addressee.id = :userId)
        order by f.updatedAt desc
        """
    )
    fun findAcceptedFor(userId: Long): List<Friendship>

    /** Pending requests addressed to [userId] (incoming). */
    @Query(
        """
        select f from Friendship f
        where f.status = com.playchess2earn.chess.friend.FriendshipStatus.PENDING
          and f.addressee.id = :userId
        order by f.createdAt desc
        """
    )
    fun findIncomingRequests(userId: Long): List<Friendship>
}
