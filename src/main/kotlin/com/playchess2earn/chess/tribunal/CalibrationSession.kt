package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import java.util.Date

/**
 * One sitting of the moderator calibration test.
 *
 * The candidate is shown resolved cases with their verdicts hidden and asked to
 * judge them; the score is how often they agreed with a panel that was
 * unanimous. Passing is a standing fact about the account, so a passed session
 * is never superseded — [CalibrationSessionRepository.existsByUserIdAndPassedTrue]
 * is the eligibility question.
 *
 * [questionsAsked] and [passMark] are stamped at start rather than read from
 * config at scoring time, for the reason [TribunalCase.closesAt] is: changing
 * the config must not move the bar under a test already in flight.
 */
@Entity
@Table(
    name = "tribunal_calibration_sessions",
    indexes = [
        Index(name = "idx_calibration_sessions_user", columnList = "user_id, started_at"),
    ],
)
class CalibrationSession(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    /** 1-based, and only ever grows: the cooldown is keyed off the last one. */
    @Column(nullable = false)
    val attempt: Int,
    @Column(name = "started_at", nullable = false)
    val startedAt: Date,
    @Column(name = "expires_at", nullable = false)
    val expiresAt: Date,
    @Column(name = "submitted_at")
    val submittedAt: Date? = null,
    @Column
    val score: Int? = null,
    @Column(name = "questions_asked", nullable = false)
    val questionsAsked: Int,
    @Column(name = "pass_mark", nullable = false)
    val passMark: Int,
    @Column(nullable = false)
    val passed: Boolean = false,
) : AbstractEntity() {
    /** Still open for answers: not submitted, and inside its window. */
    fun isLive(now: Date): Boolean = submittedAt == null && expiresAt.after(now)

    /** Ran out unanswered. Scored lazily as a failed attempt on the next read. */
    fun hasLapsed(now: Date): Boolean = submittedAt == null && !expiresAt.after(now)
}

/**
 * Mutable columns only.
 *
 * A column added to the entity but missed here is silently reset by every
 * existing call — the failure [TribunalCase.copy] names in writing.
 */
fun CalibrationSession.copy(
    submittedAt: Date? = this.submittedAt,
    score: Int? = this.score,
    passed: Boolean = this.passed,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): CalibrationSession =
    CalibrationSession(
        id = this.id,
        userId = this.userId,
        attempt = this.attempt,
        startedAt = this.startedAt,
        expiresAt = this.expiresAt,
        submittedAt = submittedAt,
        score = score,
        questionsAsked = this.questionsAsked,
        passMark = this.passMark,
        passed = passed,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
