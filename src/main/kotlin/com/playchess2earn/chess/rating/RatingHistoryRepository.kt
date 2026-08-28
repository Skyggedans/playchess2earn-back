package com.playchess2earn.chess.rating

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.Date


interface RatingHistoryRepository : JpaRepository<RatingHistory, Long> {
    fun findAllByUserIdAndVariantAndSpeedOrderByCreatedAtAsc(
        userId: Long,
        variant: GameVariant,
        speed: Speed,
    ): List<RatingHistory>

    /**
     * The snapshot(s) written for one game. A list rather than a single row
     * because [RatingHistory.gameId] carries no unique constraint — a backfill
     * re-run could leave more than one.
     */
    fun findAllByUserIdAndGameId(
        userId: Long,
        gameId: String,
    ): List<RatingHistory>

    /**
     * Each user's earliest rating in a category at or after [since] — one query
     * for a whole leaderboard page.
     *
     * "Earliest after the cut-off" rather than "latest before it" so a player
     * who has been rated inside the window always has a baseline, even if they
     * had never played in that category before it opened. Callers compare it to
     * the live rating to get a change over the window.
     *
     * Answered off `idx_rating_history_user_cat` — `(user_id, variant, speed,
     * created_at)` is exactly this predicate.
     */
    @Query(
        """
        select h.user.id as userId, h.rating as rating
        from RatingHistory h
        where h.variant = :variant and h.speed = :speed
          and h.user.id in :userIds
          and h.createdAt >= :since
          and h.createdAt = (
            select min(e.createdAt) from RatingHistory e
            where e.user.id = h.user.id and e.variant = h.variant and e.speed = h.speed
              and e.createdAt >= :since
          )
        """,
    )
    fun findBaselines(
        userIds: Collection<Long>,
        variant: GameVariant,
        speed: Speed,
        since: Date,
    ): List<RatingBaselineRow>
}

/** One user's rating at the start of a window. */
interface RatingBaselineRow {
    fun getUserId(): Long

    fun getRating(): Double
}
