package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface PuzzleAttemptRepository : JpaRepository<PuzzleAttempt, Long> {
    fun findByPlayerIdAndOrdinal(
        playerId: Long,
        ordinal: Int,
    ): PuzzleAttempt?

    fun findByPlayerIdOrderByOrdinalAsc(playerId: Long): List<PuzzleAttempt>

    /**
     * Which of [puzzleIds] this user has already been served. Authoritative
     * answer to "never re-serve a puzzle" — the Redis seen-set in front of it is
     * only a freshness heuristic and a flush must not let a known position come
     * back around and be re-rated.
     */
    @Query(
        """
            select distinct a.puzzle.id from PuzzleAttempt a
            where a.user.id = :userId and a.puzzle.id in :puzzleIds
        """,
    )
    fun findSeenPuzzleIds(
        @Param("userId") userId: Long,
        @Param("puzzleIds") puzzleIds: Collection<Long>,
    ): List<Long>

    /**
     * How many times this user has been served this puzzle. Rating is applied
     * only when this is 1 — the attempt being rated is then the sole row, which
     * caps a puzzle at one rating update per user however it came to be served.
     */
    fun countByUserIdAndPuzzleId(
        userId: Long,
        puzzleId: Long,
    ): Long
}
