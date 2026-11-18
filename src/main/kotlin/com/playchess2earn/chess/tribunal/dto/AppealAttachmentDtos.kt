package com.playchess2earn.chess.tribunal.dto

/** One attached file as its appellant and an admin see it. The storage key is never on it. */
data class AppealAttachmentDto(
    val id: Long,
    val fileName: String?,
    val contentType: String,
    val sizeBytes: Long,
    /** Epoch millis. */
    val uploadedAt: Long?,
)

/**
 * An appeal's attachments, with the limits the attach control enforces.
 *
 * The limits ride along so the client never hard-codes a cap the server could
 * change: it checks a file against these before spending a byte of upload on
 * it, and the server checks again because a client is only a claim.
 */
data class AppealAttachmentsDto(
    val attachments: List<AppealAttachmentDto>,
    val maxFiles: Int,
    val maxFileBytes: Long,
    val acceptedContentTypes: List<String>,
)

/** A link to one attachment, for an admin, for a short while. It is a credential: never logged. */
data class AppealAttachmentUrlDto(
    val url: String,
    val expiresAt: Long,
    val contentType: String,
) {
    override fun toString() = "AppealAttachmentUrlDto(expiresAt=$expiresAt)"
}
