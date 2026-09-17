package com.playchess2earn.chess.trophy

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query


interface TrophyProgressRepository : JpaRepository<TrophyProgress, Long> {

    fun findAllByUserId(userId: Long): List<TrophyProgress>

    /**
     * Marks every one of [userId]'s trophies for recomputation on next read.
     *
     * Called from the game-finish path, so it is a single targeted bulk update
     * rather than 19 loaded-and-saved entities: the alternative would put a
     * per-trophy write inside the game transaction.
     */
    @IgnorableReturnValue
    @Modifying
    @Query("update TrophyProgress t set t.computedAt = null where t.user.id = :userId")
    fun markStale(userId: Long): Int
}
