package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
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

    /**
     * Serialises one player's own writes on a session: their moves, their
     * hints and their finish (EG-778). Without it a move read before a finish
     * committed would save the player row back with `finished_at` still null,
     * and the frozen score would thaw.
     *
     * Advisory and keyed by session and player, so it never touches a row and
     * two different players never wait on each other; `pg_advisory_xact_lock`
     * returns `void`, hence the `count(*)` around it, which means nothing.
     */
    @IgnorableReturnValue
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(
        nativeQuery = true,
        value =
            "select count(*) from (select pg_advisory_xact_lock(hashtext('puzzle-seat'), " +
                "hashtext(cast(:sessionId as text) || ':' || cast(:userId as text)))) as claimed",
    )
    fun lockSeat(
        @Param("sessionId") sessionId: String,
        @Param("userId") userId: Long,
    ): Long

    /**
     * Serialises the "is anybody still playing?" decision a finish ends with.
     * Two last players finishing at once would otherwise each see the other
     * still playing, and neither would close the session — it would sit until
     * the clock. Taken after the caller's own [lockSeat], never before it.
     */
    @IgnorableReturnValue
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(
        nativeQuery = true,
        value =
            "select count(*) from (select pg_advisory_xact_lock(hashtext('puzzle-finish'), " +
                "hashtext(cast(:sessionId as text)))) as claimed",
    )
    fun lockFieldFinish(@Param("sessionId") sessionId: String): Long
}
