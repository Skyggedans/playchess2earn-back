package com.playchess2earn.chess.tribunal

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.Date

interface CalibrationSessionRepository : JpaRepository<CalibrationSession, Long> {
    fun findFirstByUserIdOrderByStartedAtDesc(userId: Long): CalibrationSession?

    /** The eligibility question: a pass is a standing fact, never superseded. */
    fun existsByUserIdAndPassedTrue(userId: Long): Boolean

    fun countByUserId(userId: Long): Long

    /**
     * Closes a sitting exactly once, whoever gets there first.
     *
     * Two callers can reach a session at the moment it runs out — the candidate
     * pressing submit, and any read of their state — and last-write-wins there
     * would either credit a lapsed paper or zero a real one. The `submitted_at
     * is null` predicate is the whole guarantee: the loser updates no rows and
     * re-reads what the winner wrote.
     *
     * Deliberately NOT `clearAutomatically`: the caller re-reads the row by id
     * straight after, and clearing the context would detach entities it is
     * still holding.
     */
    @Modifying
    @Query(
        """
        update CalibrationSession s
        set s.submittedAt = :submittedAt, s.score = :score, s.passed = :passed
        where s.id = :id and s.submittedAt is null
        """,
    )
    fun close(
        @Param("id") id: Long,
        @Param("submittedAt") submittedAt: Date,
        @Param("score") score: Int,
        @Param("passed") passed: Boolean,
    ): Int
}

interface CalibrationAnswerRepository : JpaRepository<CalibrationAnswer, Long> {
    fun findAllBySessionIdOrderByPositionAsc(sessionId: Long): List<CalibrationAnswer>
}
