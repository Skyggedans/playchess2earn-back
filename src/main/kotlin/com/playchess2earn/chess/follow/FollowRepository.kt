package com.playchess2earn.chess.follow

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query


interface FollowRepository : JpaRepository<Follow, Long> {

    fun existsByFollowerIdAndFolloweeId(followerId: Long, followeeId: Long): Boolean

    /** Removes the edge if present; returns the number of rows deleted (0 or 1). */
    @Modifying
    @Query("delete from Follow f where f.follower.id = :followerId and f.followee.id = :followeeId")
    fun deleteByFollowerIdAndFolloweeId(followerId: Long, followeeId: Long): Int

    /** How many users follow [userId]. */
    fun countByFolloweeId(userId: Long): Long

    /** How many users [userId] follows. */
    fun countByFollowerId(userId: Long): Long

    /**
     * Of [followeeIds], the subset [followerId] already follows — one query to
     * resolve the "following" flag for a whole leaderboard page.
     */
    @Query(
        """
        select f.followee.id from Follow f
        where f.follower.id = :followerId and f.followee.id in :followeeIds
        """
    )
    fun findFollowedIds(followerId: Long, followeeIds: Collection<Long>): List<Long>
}
