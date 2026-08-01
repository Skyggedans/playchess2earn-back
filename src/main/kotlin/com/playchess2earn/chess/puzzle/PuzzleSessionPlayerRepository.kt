package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository

interface PuzzleSessionPlayerRepository : JpaRepository<PuzzleSessionPlayer, Long> {
    fun findBySessionId(sessionId: String): List<PuzzleSessionPlayer>

    fun findBySessionIdAndUserId(
        sessionId: String,
        userId: Long,
    ): PuzzleSessionPlayer?

    fun countBySessionId(sessionId: String): Int
}
