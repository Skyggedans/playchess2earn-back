package com.playchess2earn.chess.rating

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.data.jpa.repository.JpaRepository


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
}
