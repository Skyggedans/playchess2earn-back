package com.playchess2earn.chess.kyc.dto

import com.playchess2earn.chess.kyc.KycDocument
import com.playchess2earn.chess.kyc.KycDocumentKind
import com.playchess2earn.chess.kyc.KycDocumentStatus
import com.playchess2earn.chess.kyc.KycIdDocumentType
import com.playchess2earn.chess.kyc.KycVerification
import com.playchess2earn.chess.kyc.KycVerificationStatus
import com.playchess2earn.chess.shared.kyc.KycStatus
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/**
 * Where the account stands, and everything a screen needs to draw that.
 *
 * One shape for all three user-facing endpoints, so a client that has just
 * uploaded, just submitted, or is simply polling reads the same thing back.
 *
 * [maxDocumentBytes] and [acceptedContentTypes] ride here rather than being
 * discoverable only by provoking a 400: every number a refusal panel draws
 * should come from a status payload, never out of an error body.
 *
 * There is no URL to the caller's own documents. They uploaded them and do not
 * need them back, and a signed link to a passport photograph outlives the
 * screenshot somebody takes of it.
 *
 * The allowance figures are not here either. They are computed by the
 * withdrawal quote, which is their one owner.
 */
data class KycStandingDto(
    val status: KycStatus,
    val verified: Boolean,
    val submittedAt: Long?,
    val decidedAt: Long?,
    val reviewEtaHours: Int,
    /** Both documents are present and this attempt has not been sent yet. */
    val canSubmit: Boolean,
    val documents: List<KycDocumentDto>,
    /** The reviewer's overall note. Free text, written to be read by this user. */
    val decisionNote: String?,
    val maxDocumentBytes: Long,
    val acceptedContentTypes: List<String>,
)

data class KycDocumentDto(
    val kind: KycDocumentKind,
    val status: KycDocumentStatus,
    val uploadedAt: Long?,
    /** The owner's own name for the photo, shown so they recognise what they sent; never a link. */
    val fileName: String?,
    /** Which document failed and why, so a re-take fixes the right thing. */
    val rejectionReason: String?,
)

/** One document, as an admin sees it. Carries no signed URL — those are asked for singly. */
data class KycAdminDocumentDto(
    val kind: KycDocumentKind,
    val status: KycDocumentStatus,
    val contentType: String,
    val sizeBytes: Long,
    val uploadedAt: Long?,
    val rejectionReason: String?,
    /** The owner's own name for the photo, shown so they recognise what they sent; never a link. */
    val fileName: String?,
    /** False once the retention sweep has taken the file. */
    val isAvailable: Boolean,
)

/**
 * A submission in the review queue.
 *
 * [toString] is overridden because the default would print an e-mail address
 * into any log line that touches one of these.
 */
data class KycAdminDto(
    val id: Long,
    val userId: Long,
    val nickname: String,
    val email: String,
    val status: KycVerificationStatus,
    val submittedAt: Long?,
    val decidedAt: Long?,
    val reviewedBy: Long?,
    val decisionNote: String?,
    val documents: List<KycAdminDocumentDto>,
    /**
     * For a suspected duplicate, the account whose approval carries the same
     * document (EG-844). Admin-only: the player's own standing never names it.
     */
    val duplicateOfUserId: Long? = null,
) {
    override fun toString() = "KycAdminDto(id=$id, userId=$userId, status=$status)"
}

/**
 * What the reviewer reads off the document when approving it (EG-844). Only
 * its keyed fingerprint is stored; [toString] leaves the number out of logs.
 */
data class KycApproveDto(
    /** ISO 3166-1 alpha-2 issuing country. */
    @field:Pattern(regexp = "^[A-Za-z]{2}$")
    val country: String,
    val documentType: KycIdDocumentType,
    @field:NotBlank
    @field:Size(max = 64)
    val documentNumber: String,
) {
    override fun toString() = "KycApproveDto(country=$country, documentType=$documentType)"
}

/**
 * A time-limited link to one document.
 *
 * [toString] is overridden because a signed URL is a bearer credential to a
 * passport photograph, and the default would put it in a log.
 */
data class KycDocumentUrlDto(
    val url: String,
    val expiresAt: Long,
    val contentType: String,
) {
    override fun toString() = "KycDocumentUrlDto(expiresAt=$expiresAt)"
}

/**
 * Why a submission was refused.
 *
 * At least one of the three must say something: a rejection that names nothing
 * produces a re-upload of the same photograph.
 */
data class KycRejectDto(
    @field:Size(max = 500)
    val idDocumentReason: String? = null,
    @field:Size(max = 500)
    val selfieReason: String? = null,
    @field:Size(max = 500)
    val note: String? = null,
) {
    val isEmpty: Boolean
        get() = idDocumentReason.isNullOrBlank() && selfieReason.isNullOrBlank() && note.isNullOrBlank()
}

fun KycDocument.toDto() =
    KycDocumentDto(
        kind = kind,
        status = status,
        uploadedAt = createdAt?.time,
        fileName = fileName,
        rejectionReason = rejectionReason,
    )

fun KycDocument.toAdminDto() =
    KycAdminDocumentDto(
        kind = kind,
        status = status,
        contentType = contentType,
        sizeBytes = sizeBytes,
        uploadedAt = createdAt?.time,
        rejectionReason = rejectionReason,
        fileName = fileName,
        isAvailable = objectKey != null,
    )

fun KycVerification.toAdminDto(duplicateOfUserId: Long? = null) =
    KycAdminDto(
        id = id!!,
        userId = user.id!!,
        nickname = user.nickname,
        email = user.email,
        status = status,
        submittedAt = submittedAt?.time,
        decidedAt = decidedAt?.time,
        reviewedBy = reviewedBy,
        decisionNote = decisionNote,
        documents = documents.sortedBy { it.kind }.map { it.toAdminDto() },
        duplicateOfUserId = duplicateOfUserId,
    )
