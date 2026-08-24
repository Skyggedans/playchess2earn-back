package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.OneToOne
import jakarta.persistence.Table
import java.util.Date

/**
 * A brand's quiz, and the only piece of sponsor-authored copy players ever see.
 *
 * ### Why it has a review state
 *
 * Everything else a sponsor buys is a number: a budget, a cap, a reward. This
 * is text a brand writes and the platform shows to its players, which makes it
 * the one place a sponsor could put something the platform would not say. It
 * therefore cannot serve until somebody has read it — [SponsorQuizStatus] is
 * that gate, and `SponsorQuizService` will not hand out an unapproved quiz
 * whatever the mission says.
 *
 * **The gate is a state, not a team.** Nothing here creates reviewers; it makes
 * their absence visible, because an unreviewed quiz simply never goes live and
 * a campaign carrying one refuses to launch.
 *
 * ### Editing sends it back
 *
 * Approval is of *this text*, not of the brand. Any edit returns the quiz to
 * DRAFT, for the same reason `SponsorConsent` snapshots the wording it was
 * granted against: an approval that survived a rewrite would approve something
 * nobody read.
 */
@Entity
@Table(name = "sponsor_quizzes")
class SponsorQuiz(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    /** One quiz per mission — the mission is what pays for passing it. */
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "mission_id", nullable = false, unique = true)
    val mission: SponsorMission,

    @Column(nullable = false, length = 200)
    val title: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val status: SponsorQuizStatus = SponsorQuizStatus.DRAFT,

    /**
     * How many correct answers count as a pass. Defaults to all of them when
     * the questions are written; a quiz nobody can fail is not a quiz.
     */
    @Column(name = "pass_score", nullable = false)
    val passScore: Int = 1,

    /** Why a reviewer sent it back. Shown to the brand, never to a player. */
    @Column(name = "review_note", length = 400)
    val reviewNote: String? = null,

    @Column(name = "reviewed_at")
    val reviewedAt: Date? = null,

    @Column(name = "reviewed_by_user_id")
    val reviewedByUserId: Long? = null,
) : AbstractEntity()

fun SponsorQuiz.copy(
    title: String = this.title,
    status: SponsorQuizStatus = this.status,
    passScore: Int = this.passScore,
    reviewNote: String? = this.reviewNote,
    reviewedAt: Date? = this.reviewedAt,
    reviewedByUserId: Long? = this.reviewedByUserId,
): SponsorQuiz = SponsorQuiz(
    id = this.id,
    mission = this.mission,
    title = title,
    status = status,
    passScore = passScore,
    reviewNote = reviewNote,
    reviewedAt = reviewedAt,
    reviewedByUserId = reviewedByUserId,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}

/**
 * Where a brand's quiz is in review.
 *
 * Adding a value REQUIRES a Flyway migration widening the
 * `sponsor_quizzes.status` CHECK constraint.
 */
enum class SponsorQuizStatus {
    /** Being written. Editable, and invisible to players. */
    DRAFT,

    /** Submitted. Still invisible; waiting for somebody to read it. */
    PENDING_REVIEW,

    /** Read and allowed. The only state a player ever sees. */
    APPROVED,

    /** Read and refused, with a note. Back to DRAFT on the next edit. */
    REJECTED,
    ;

    val isEditable: Boolean get() = this == DRAFT || this == REJECTED

    val isServable: Boolean get() = this == APPROVED
}
