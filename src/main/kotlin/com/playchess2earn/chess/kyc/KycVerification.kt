package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import java.util.Date

/**
 * One attempt at proving who owns an account.
 *
 * The row outlives the photographs it was decided on. [purgedAt] says the files
 * are gone; everything else — who decided, when, and what they said — stays,
 * because that is the record the collection was justified by. See V105.
 *
 * [reviewedBy] is the admin id as a scalar (no FK, matching the repo's
 * cross-module id style). [decisionNote] is written by a person and read by the
 * person it is about; there is deliberately no second, private note field.
 */
@Entity
@Table(
    name = "kyc_verifications",
    indexes = [
        Index(name = "idx_kyc_verifications_status", columnList = "status, submitted_at"),
        // The attempt begun last (EG-513, V137).
        Index(name = "idx_kyc_verifications_user", columnList = "user_id, created_at"),
    ],
)
class KycVerification(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val status: KycVerificationStatus = KycVerificationStatus.DRAFT,
    @Column(name = "submitted_at")
    val submittedAt: Date? = null,
    @Column(name = "decided_at")
    val decidedAt: Date? = null,
    @Column(name = "reviewed_by")
    val reviewedBy: Long? = null,
    @Column(name = "decision_note", length = 500)
    val decisionNote: String? = null,
    @Column(name = "purged_at")
    val purgedAt: Date? = null,
    /**
     * The approved document's keyed fingerprint ([KycDocumentFingerprints]),
     * never its number (EG-844). Unique among approvals (V170): one document,
     * one verified account. Outlives the photographs, which is the point.
     */
    @Column(name = "document_fingerprint", length = 64)
    val documentFingerprint: String? = null,
    @OneToMany(
        mappedBy = "verification",
        fetch = FetchType.LAZY,
        cascade = [CascadeType.ALL],
        orphanRemoval = true,
    )
    val documents: MutableList<KycDocument> = mutableListOf(),
) : AbstractEntity() {
    fun copy(
        status: KycVerificationStatus = this.status,
        submittedAt: Date? = this.submittedAt,
        decidedAt: Date? = this.decidedAt,
        reviewedBy: Long? = this.reviewedBy,
        decisionNote: String? = this.decisionNote,
        purgedAt: Date? = this.purgedAt,
        documentFingerprint: String? = this.documentFingerprint,
    ) = KycVerification(
        id = this.id,
        user = this.user,
        status = status,
        submittedAt = submittedAt,
        decidedAt = decidedAt,
        reviewedBy = reviewedBy,
        decisionNote = decisionNote,
        purgedAt = purgedAt,
        documentFingerprint = documentFingerprint,
        documents = this.documents,
    )
}
