package com.playchess2earn.chess.puzzle

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface PuzzleAttemptRepository : JpaRepository<PuzzleAttempt, Long> {
    fun findByPlayerIdAndOrdinal(
        playerId: Long,
        ordinal: Int,
    ): PuzzleAttempt?

    fun findByPlayerIdOrderByOrdinalAsc(playerId: Long): List<PuzzleAttempt>

    /**
     * The puzzle already served at [ordinal] in this session, whoever it was
     * served to.
     *
     * A race is only a race if everyone solves the same stream, so the first
     * player to reach a position picks it and the rest inherit it — no separate
     * sequence table needed.
     */
    @Query(
        """
            select a.puzzle from PuzzleAttempt a
            where a.player.session.id = :sessionId and a.ordinal = :ordinal
        """,
    )
    fun findSharedPuzzle(
        @Param("sessionId") sessionId: String,
        @Param("ordinal") ordinal: Int,
    ): List<Puzzle>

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

    /**
     * One player's rolling window of paid, settled attempts, newest first, with
     * the puzzle fetched — what the fair-play score reads (EG-818). A free
     * attempt never counts: its solution is public and nothing is paid on it.
     */
    @Query(
        """
            select a from PuzzleAttempt a
            join fetch a.puzzle
            where a.user.id = :userId
              and a.player.session.mode <> com.playchess2earn.chess.puzzle.PuzzleMode.FREE
              and a.result in :results
              and a.settledAt >= :since
            order by a.settledAt desc
        """,
    )
    fun findRecentPaidSettled(
        @Param("userId") userId: Long,
        @Param("since") since: Instant,
        @Param("results") results: Collection<PuzzleAttemptResult>,
        page: Pageable,
    ): List<PuzzleAttempt>
}
