package com.playchess2earn.chess.follow

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import com.playchess2earn.chess.user.User
import org.springframework.data.jpa.repository.Query


interface FollowRepository : JpaRepository<Follow, Long> {

    fun existsByFollowerIdAndFolloweeId(followerId: Long, followeeId: Long): Boolean

    /** Removes the edge if present; returns the number of rows deleted (0 or 1). */
    @IgnorableReturnValue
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

    /**
     * Everyone [followerId] follows, most recently followed first — by when,
     * never by id (EG-513): each replica hands out ids from a block of its own.
     *
     * Unbounded on purpose: a follow list is a personal, hand-curated set, and
     * the caller that needs it (the tournament page's "Following" card) has to
     * intersect the whole set with the boards in play, not a page of it.
     */
    @Query("select f.followee from Follow f where f.follower.id = :followerId order by f.createdAt desc, f.id desc")
    fun findFollowees(followerId: Long): List<User>
}
