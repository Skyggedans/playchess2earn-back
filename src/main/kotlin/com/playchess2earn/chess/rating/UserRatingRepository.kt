package com.playchess2earn.chess.rating

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.data.jpa.repository.JpaRepository


interface UserRatingRepository : JpaRepository<UserRating, Long> {
    fun findByUserIdAndVariantAndSpeed(userId: Long, variant: GameVariant, speed: Speed): UserRating?
    fun findAllByUserId(userId: Long): List<UserRating>

    /** One category's ratings for a whole page of players, in one query. */
    fun findAllByUserIdInAndVariantAndSpeed(
        userIds: Collection<Long>,
        variant: GameVariant,
        speed: Speed,
    ): List<UserRating>
}
