package com.playchess2earn.chess.tribunal

import org.springframework.data.jpa.repository.JpaRepository

interface CalibrationSessionRepository : JpaRepository<CalibrationSession, Long> {
    fun findFirstByUserIdOrderByStartedAtDesc(userId: Long): CalibrationSession?

    /** The eligibility question: a pass is a standing fact, never superseded. */
    fun existsByUserIdAndPassedTrue(userId: Long): Boolean

    fun countByUserId(userId: Long): Long
}

interface CalibrationAnswerRepository : JpaRepository<CalibrationAnswer, Long> {
    fun findAllBySessionIdOrderByPositionAsc(sessionId: Long): List<CalibrationAnswer>
}
