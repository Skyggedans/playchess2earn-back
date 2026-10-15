package com.playchess2earn.chess.kyc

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
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.util.Date

/** Which of the two photographs this is. */
enum class KycDocumentKind {
    /** Passport, ID card or driving licence — the front. */
    ID_DOCUMENT,

    /** The account holder, to be matched against the document. */
    SELFIE,
}

/** What a reviewer made of one photograph. */
enum class KycDocumentStatus {
    /** Received, not yet judged. */
    UPLOADED,

    /** Good enough to decide on. */
    ACCEPTED,

    /** Not good enough, with a reason the uploader can act on. */
    REJECTED,
}

/**
 * One uploaded photograph.
 *
 * [objectKey] is nullable and stays nullable: the retention sweep clears it and
 * keeps the row, so a purged document says a document was seen without still
 * holding it. The key never leaves the server — it is not on any DTO — and a
 * reviewer reaches the file through a short-lived signed URL instead.
 */
@Entity
@Table(name = "kyc_documents")
class KycDocument(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "verification_id", referencedColumnName = "id", nullable = false)
    val verification: KycVerification,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val kind: KycDocumentKind,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val status: KycDocumentStatus = KycDocumentStatus.UPLOADED,
    @Column(name = "object_key")
    val objectKey: String? = null,
    @Column(name = "content_type", nullable = false)
    val contentType: String,
    @Column(name = "size_bytes", nullable = false)
    val sizeBytes: Long,
    @Column(name = "rejection_reason", length = 500)
    val rejectionReason: String? = null,
    @Column(name = "purged_at")
    val purgedAt: Date? = null,
    /** The photograph's name as the uploader sent it, shown back to them. */
    @Column(name = "file_name")
    val fileName: String? = null,
) : AbstractEntity() {
    fun copy(
        status: KycDocumentStatus = this.status,
        objectKey: String? = this.objectKey,
        rejectionReason: String? = this.rejectionReason,
        purgedAt: Date? = this.purgedAt,
        fileName: String? = this.fileName,
    ) = KycDocument(
        id = this.id,
        verification = this.verification,
        kind = this.kind,
        status = status,
        objectKey = objectKey,
        contentType = this.contentType,
        sizeBytes = this.sizeBytes,
        rejectionReason = rejectionReason,
        purgedAt = purgedAt,
        fileName = fileName,
    )
}
