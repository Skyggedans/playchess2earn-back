package com.playchess2earn.chess.friend

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query


interface FriendRepository : JpaRepository<Friendship, Long> {

    /**
     * Atomically flip a still-pending edge to ACCEPTED. Returns the number of
     * rows updated — 0 when the request was already resolved, which lets the
     * caller stay idempotent under a double-accept race (no DB version column).
     */
    @Modifying
    @Query(
        """
        update Friendship f
        set f.status = com.playchess2earn.chess.friend.FriendshipStatus.ACCEPTED
        where f.id = :id and f.status = com.playchess2earn.chess.friend.FriendshipStatus.PENDING
        """
    )
    fun acceptPending(id: Long): Int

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

    /** Ids of [userId]'s accepted friends (the other side of each accepted edge). */
    @Query(
        """
        select case when f.requester.id = :userId then f.addressee.id else f.requester.id end
        from Friendship f
        where f.status = com.playchess2earn.chess.friend.FriendshipStatus.ACCEPTED
          and (f.requester.id = :userId or f.addressee.id = :userId)
        """
    )
    fun findAcceptedFriendIds(userId: Long): List<Long>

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
