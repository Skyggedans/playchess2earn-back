package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.util.Date

/**
 * One question in a [CalibrationSession], and what the candidate said about it.
 *
 * [expected] is snapshotted when the question is DRAWN, never read back off the
 * case at scoring time: an appeal can overturn a case between the question
 * being asked and answered, and a candidate must not be marked wrong for the
 * answer that was right when they were asked it.
 */
@Entity
@Table(
    name = "tribunal_calibration_answers",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_calibration_answers", columnNames = ["session_id", "case_id"]),
    ],
    indexes = [
        Index(name = "idx_calibration_answers_session", columnList = "session_id, position"),
    ],
)
class CalibrationAnswer(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "session_id", nullable = false)
    val sessionId: Long,
    @Column(name = "case_id", nullable = false)
    val caseId: Long,
    /** 1-based order within the session; what the client submits against. */
    @Column(nullable = false)
    val position: Int,
    @Column
    @Enumerated(EnumType.STRING)
    val answer: VoteChoice? = null,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val expected: Verdict,
    @Column
    val correct: Boolean? = null,
) : AbstractEntity()

/** Mutable columns only — see [CalibrationSession.copy]. */
fun CalibrationAnswer.copy(
    answer: VoteChoice? = this.answer,
    correct: Boolean? = this.correct,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): CalibrationAnswer =
    CalibrationAnswer(
        id = this.id,
        sessionId = this.sessionId,
        caseId = this.caseId,
        position = this.position,
        answer = answer,
        expected = this.expected,
        correct = correct,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
