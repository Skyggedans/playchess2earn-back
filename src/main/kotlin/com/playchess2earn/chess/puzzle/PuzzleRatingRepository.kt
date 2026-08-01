package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository

interface PuzzleRatingRepository : JpaRepository<PuzzleRating, Long> {
    fun findByUserId(userId: Long): PuzzleRating?
}
