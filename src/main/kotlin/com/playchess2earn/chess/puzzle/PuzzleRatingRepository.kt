package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

/** One user's current puzzle rating, for a lookup over many users at once. */
interface PuzzleUserRatingRow {
    val userId: Long
    val rating: Double
}

interface PuzzleRatingRepository : JpaRepository<PuzzleRating, Long> {
    fun findByUserId(userId: Long): PuzzleRating?

    /**
     * The ratings of every user in [userIds] who has one. A user without a
     * ladder yields no row; the caller supplies the default.
     */
    @Query(
        """
            select r.user.id as userId, r.rating as rating
            from PuzzleRating r
            where r.user.id in :userIds
        """,
    )
    fun findRatingsByUserIdIn(
        @Param("userIds") userIds: Collection<Long>,
    ): List<PuzzleUserRatingRow>
}
