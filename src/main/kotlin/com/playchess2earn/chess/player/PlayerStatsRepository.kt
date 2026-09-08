package com.playchess2earn.chess.player

import com.playchess2earn.chess.user.User
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param


/** A user's (rounded) rating in the selected rating-type-bar category. */
interface PlayerCategoryRatingRow {
    val userId: Long
    val rating: Int
}

/**
 * The one aggregate a page still computes on demand.
 *
 * Games, wins, form, trend and money used to live here too, as grouped scans
 * over `games ⋈ lobby` keyed on the ids a page had already selected — enough to
 * render a page and never enough to order the board. They now come off the
 * [PlayerStats] read model instead, in one primary-key batch read.
 *
 * The per-category rating stays: denormalising it would mean seven more columns
 * that change on every rated game, and it is read only while the rating-type bar
 * is off "All".
 */
interface PlayerStatsRepository : Repository<User, Long> {
    /**
     * Each user's best (max) played rating in the rating-type-bar category —
     * matched on whichever of [variant] / [speed] is non-null (the other is
     * ignored). Only categories the user has actually played (games_count > 0)
     * count; users with none are simply absent from the result.
     */
    @Query(
        nativeQuery = true,
        value = """
            select ur.user_id as "userId", cast(round(max(ur.rating)) as int) as "rating"
            from user_ratings ur
            where ur.user_id in (:userIds)
              and ur.games_count > 0
              and (cast(:variant as varchar) is null or ur.variant = cast(:variant as varchar))
              and (cast(:speed as varchar) is null or ur.speed = cast(:speed as varchar))
            group by ur.user_id
        """,
    )
    fun categoryRatingsFor(
        @Param("userIds") userIds: Collection<Long>,
        @Param("variant") variant: String?,
        @Param("speed") speed: String?,
    ): List<PlayerCategoryRatingRow>
}
