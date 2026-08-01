package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface PuzzleSessionRepository : JpaRepository<PuzzleSession, String> {
    /**
     * Moves a session between states only if it is still in the state the caller
     * observed. Returns the number of rows changed, so a caller that reads 0
     * knows another node (or another tab) got there first — this is the guard
     * that keeps every transition single-shot across the cluster.
     */
    @Modifying
    @Query(
        """
            update PuzzleSession s
            set s.status = :next
            where s.id = :id and s.status = :expected
        """,
    )
    fun transition(
        @Param("id") id: String,
        @Param("expected") expected: PuzzleSessionStatus,
        @Param("next") next: PuzzleSessionStatus,
    ): Int

    @Query(
        """
            select s from PuzzleSession s
            join PuzzleSessionPlayer p on p.session = s
            where p.user.id = :userId and s.status in :statuses
            order by s.createdAt desc
        """,
    )
    fun findByParticipant(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<PuzzleSessionStatus>,
    ): List<PuzzleSession>

    /** Live sessions whose clock has run out — the deadline sweeper's input. */
    fun findByStatusInAndDeadlineAtBefore(
        statuses: Collection<PuzzleSessionStatus>,
        deadline: Instant,
    ): List<PuzzleSession>

    /** Sessions stuck waiting for a field that never filled. */
    fun findByStatusAndCreatedAtBefore(
        status: PuzzleSessionStatus,
        createdBefore: java.util.Date,
    ): List<PuzzleSession>
}
