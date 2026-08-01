package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository

interface PuzzleStatsRepository : JpaRepository<PuzzleStats, Long> {
    fun findByUserId(userId: Long): PuzzleStats?
}
