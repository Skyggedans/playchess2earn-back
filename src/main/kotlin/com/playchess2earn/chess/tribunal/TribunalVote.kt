package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import java.util.Date


/**
 * One assigned reviewer's slot on a case. Inserted unsealed at case open (vote /
 * rationale / sealedAt NULL); sealing a vote fills them. Voting is blind — the
 * query layer hides other reviewers' vote/rationale until the verdict. [caseId]
 * is a scalar FK (no `@ManyToOne` graph).
 */
@Entity
@Table(
    name = "tribunal_votes",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_tribunal_votes", columnNames = ["case_id", "reviewer_nickname"]),
    ],
    indexes = [
        Index(name = "idx_tribunal_votes_case", columnList = "case_id"),
        Index(name = "idx_tribunal_votes_reviewer", columnList = "reviewer_nickname"),
    ],
)
class TribunalVote(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "case_id")
    val caseId: Long,

    @Column(name = "reviewer_nickname")
    val reviewerNickname: String,

    @Column
    @Enumerated(EnumType.STRING)
    val vote: VoteChoice? = null,

    // Prose, TEXT as its migration declared (EG-500): at varchar(255) a
    // reviewer who explained a vote at length could not seal it.
    @Column(columnDefinition = "text")
    val rationale: String? = null,

    @Column(name = "sealed_at")
    val sealedAt: Date? = null,
) : AbstractEntity()

fun TribunalVote.copy(
    vote: VoteChoice? = this.vote,
    rationale: String? = this.rationale,
    sealedAt: Date? = this.sealedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): TribunalVote = TribunalVote(
    id = this.id,
    caseId = this.caseId,
    reviewerNickname = this.reviewerNickname,
    vote = vote,
    rationale = rationale,
    sealedAt = sealedAt,
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}
