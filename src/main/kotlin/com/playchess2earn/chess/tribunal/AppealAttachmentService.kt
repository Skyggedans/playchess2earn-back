package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.util.ImageSniffer
import com.playchess2earn.chess.shared.util.sanitiseUploadFileName
import com.playchess2earn.chess.tribunal.dto.AppealAttachmentDto
import com.playchess2earn.chess.tribunal.dto.AppealAttachmentUrlDto
import com.playchess2earn.chess.tribunal.dto.AppealAttachmentsDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.web.multipart.MultipartFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.Duration
import java.util.UUID

/**
 * The files an appellant attaches to their appeal, kept where nobody else can
 * read them (EG-783).
 *
 * Stored through [PrivateFileService], the bucket identity documents use: no
 * ACL, no public read, and a reader reaches an object only through a signed
 * link. Three people-shaped rules sit on top of it:
 *
 * - **Only the appellant attaches**, and only while their appeal is open. A
 *   decided hearing takes no more evidence.
 * - **The appellant reads the list back** — name, type and size — and never
 *   gets a link: they have the file already, and a signed link outlives the
 *   screenshot somebody takes of it. The same rule KYC follows.
 * - **An admin downloads**, one file per request, through a link that expires
 *   in minutes. Everybody else is refused with 403 — the Tribunal panel
 *   included, which is made of ordinary players.
 *
 * Uploaded one file per request rather than as a part of the appeal itself:
 * each fits under the API's proxy body cap on its own where five would not,
 * and the client can show each file's progress.
 */
@Service
class AppealAttachmentService(
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val attachmentRepository: AppealAttachmentRepository,
    private val privateFileService: PrivateFileService,
) {
    /**
     * Stores one file on the caller's open appeal.
     *
     * Every refusal that costs nothing comes first; the bytes go to the bucket
     * BEFORE the appeal's row lock is taken, so a slow upload never holds up a
     * reviewer's vote. Under the lock the open state and the count are read
     * again — two uploads racing for the fifth place both passed the unlocked
     * count — and the loser's object is removed.
     */
    @Transactional
    fun upload(
        appealCaseId: Long,
        viewer: User,
        file: MultipartFile,
    ): AppealAttachmentDto {
        val appeal = appealOf(appealCaseId)

        if (appeal.accusedNickname != viewer.nickname) {
            throw ApiException(HttpStatus.FORBIDDEN, "This appeal is not yours")
        }

        requireRoom(appeal)

        val checked = check(file)
        val key =
            privateFileService.upload(
                key = "tribunal/appeals/$appealCaseId/${UUID.randomUUID()}",
                bytes = checked.bytes,
                contentType = checked.contentType,
            )

        deleteOnRollback(key)

        val locked =
            tribunalCaseRepository.findByIdForUpdate(appealCaseId)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such appeal")

        requireRoom(locked)

        val saved =
            attachmentRepository.save(
                AppealAttachment(
                    appealCaseId = appealCaseId,
                    objectKey = key,
                    fileName = sanitiseUploadFileName(file.originalFilename, MAX_FILE_NAME_LENGTH),
                    contentType = checked.contentType,
                    sizeBytes = checked.bytes.size.toLong(),
                ),
            )

        return saved.toDto()
    }

    /** The appeal's files, for its appellant or an admin; 403 to anybody else. */
    @Transactional(readOnly = true)
    fun list(
        appealCaseId: Long,
        viewer: User,
    ): AppealAttachmentsDto {
        val appeal = appealOf(appealCaseId)

        if (appeal.accusedNickname != viewer.nickname && !viewer.isAdmin()) {
            throw ApiException(HttpStatus.FORBIDDEN, "This appeal is not yours")
        }

        return AppealAttachmentsDto(
            attachments = attachmentRepository.findAllByAppealCaseIdOrderByCreatedAtAscIdAsc(appealCaseId).map { it.toDto() },
            maxFiles = MAX_FILES,
            maxFileBytes = MAX_FILE_BYTES,
            acceptedContentTypes = ACCEPTED_CONTENT_TYPES,
        )
    }

    /**
     * A short-lived link to one file, for an admin.
     *
     * The URL rule under `/admin/tribunal` already refuses everybody else; the
     * check here is so a second caller of this method cannot forget it.
     */
    @Transactional(readOnly = true)
    fun downloadUrl(
        appealCaseId: Long,
        attachmentId: Long,
        viewer: User,
    ): AppealAttachmentUrlDto {
        if (!viewer.isAdmin()) {
            throw ApiException(HttpStatus.FORBIDDEN, "Only an admin can open an appeal's files")
        }

        val attachment =
            attachmentRepository.findByIdAndAppealCaseId(attachmentId, appealCaseId)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such attachment")

        return AppealAttachmentUrlDto(
            url = privateFileService.signedDownloadUrl(attachment.objectKey, SIGNED_URL_TTL),
            expiresAt = System.currentTimeMillis() + SIGNED_URL_TTL.toMillis(),
            contentType = attachment.contentType,
        )
    }

    private fun appealOf(appealCaseId: Long): TribunalCase =
        tribunalCaseRepository
            .findById(appealCaseId)
            .orElse(null)
            ?.takeIf { it.appealOfCaseId != null }
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such appeal")

    private fun requireRoom(appeal: TribunalCase) {
        if (appeal.status != CaseStatus.OPEN) {
            throw ApiException(HttpStatus.CONFLICT, "This appeal has been decided and takes no more files")
        }

        if (attachmentRepository.countByAppealCaseId(appeal.id!!) >= MAX_FILES) {
            throw ApiException(HttpStatus.CONFLICT, "An appeal can carry at most $MAX_FILES files")
        }
    }

    /**
     * Every check a file passes before a byte of it reaches the bucket.
     *
     * The declared type is a claim, so the bytes are sniffed: an image's
     * signature, a PDF's `%PDF-` header, and for plain text, valid UTF-8 with
     * no NUL in it — which is what tells a text file from a binary renamed to
     * `.txt`.
     */
    internal fun check(file: MultipartFile): CheckedFile {
        if (file.isEmpty) {
            throw ApiException(HttpStatus.BAD_REQUEST, "The file is empty")
        }

        if (file.size > MAX_FILE_BYTES) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A file must be at most ${MAX_FILE_BYTES / 1024 / 1024} MB")
        }

        val contentType = file.contentType?.lowercase()?.substringBefore(';')?.trim()

        if (contentType == null || contentType !in ACCEPTED_CONTENT_TYPES) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A file must be a JPEG, PNG or WebP image, a PDF or plain text")
        }

        val bytes = file.bytes

        // The part's declared size and its bytes can disagree; the bytes win.
        if (bytes.isEmpty() || bytes.size > MAX_FILE_BYTES) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A file must be at most ${MAX_FILE_BYTES / 1024 / 1024} MB")
        }

        if (!looksLike(contentType, bytes)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That file is not the type it claims to be")
        }

        val stored = if (contentType == TEXT) "$TEXT; charset=utf-8" else contentType

        return CheckedFile(bytes, stored)
    }

    private fun looksLike(
        contentType: String,
        bytes: ByteArray,
    ): Boolean =
        when (contentType) {
            PDF -> bytes.size >= PDF_MAGIC.size && bytes.copyOfRange(0, PDF_MAGIC.size).contentEquals(PDF_MAGIC)
            TEXT -> isPlainText(bytes)
            else -> ImageSniffer.looksLike(contentType, bytes)
        }

    private fun isPlainText(bytes: ByteArray): Boolean {
        if (bytes.any { it == 0.toByte() }) return false

        return try {
            // Decoded only to be refused if it cannot be; the text is not kept.
            val _ =
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))

            true
        } catch (_: CharacterCodingException) {
            false
        }
    }

    /**
     * Removes the object again if the row never commits.
     *
     * The upload happens inside the transaction but the bucket is not part of
     * it, so a refusal under the lock — or any failure after — would otherwise
     * leave a stranger's file stored with nothing pointing at it.
     */
    private fun deleteOnRollback(key: String) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return

        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) return

                    runCatching { privateFileService.delete(key) }
                        .onFailure { log.warn("Could not remove an appeal attachment that was never recorded", it) }
                }
            },
        )
    }

    private fun AppealAttachment.toDto() =
        AppealAttachmentDto(
            id = id!!,
            fileName = fileName,
            contentType = contentType,
            sizeBytes = sizeBytes,
            uploadedAt = createdAt?.time,
        )

    private fun User.isAdmin() = UserRole.ADMIN in roles

    internal class CheckedFile(
        val bytes: ByteArray,
        val contentType: String,
    )

    companion object {
        /** How many files one appeal carries. */
        const val MAX_FILES = 5

        /** Ceiling for one file. Must fit under `spring.servlet.multipart.max-file-size`. */
        const val MAX_FILE_BYTES = 10L * 1024 * 1024

        /** The longest file name kept; the column is VARCHAR(120). */
        const val MAX_FILE_NAME_LENGTH = 120

        private const val PDF = "application/pdf"
        private const val TEXT = "text/plain"

        private val PDF_MAGIC = "%PDF-".toByteArray(Charsets.US_ASCII)

        /** How long an admin's link to a file stays usable. It is a credential. */
        val SIGNED_URL_TTL: Duration = Duration.ofMinutes(5)

        val ACCEPTED_CONTENT_TYPES = listOf("image/jpeg", "image/png", "image/webp", PDF, TEXT)

        private val log = LoggerFactory.getLogger(AppealAttachmentService::class.java)
    }
}
