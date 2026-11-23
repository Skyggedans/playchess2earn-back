package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.LocalDate

/**
 * How many coach questions one player asked on one UTC day (EG-794).
 *
 * One row per player and day, opened by the first question and bumped in place
 * by the later ones (`CoachQuestionUsageRepository.reserve`), which is also
 * what refuses a question past the day's free allowance. No FK on the user, as
 * on the other counters: a counter must never be what stops an account from
 * being removed.
 */
@Entity
@Table(
    name = "coach_question_usage",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_coach_question_usage",
            columnNames = ["user_id", "day"],
        ),
    ],
)
class CoachQuestionUsage(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(nullable = false)
    val day: LocalDate,
    @Column(nullable = false)
    val questions: Int = 0,
) : AbstractEntity()
