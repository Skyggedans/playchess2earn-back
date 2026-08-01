package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository

interface PuzzleRatingHistoryRepository : JpaRepository<PuzzleRatingHistory, Long> {
    fun findTop100ByUserIdOrderByCreatedAtAsc(userId: Long): List<PuzzleRatingHistory>
}
