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
}
