package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.kyc.dto.KycAdminDto
import com.playchess2earn.chess.kyc.dto.KycDocumentUrlDto
import com.playchess2earn.chess.kyc.dto.KycRejectDto
import com.playchess2earn.chess.kyc.dto.KycStandingDto
import com.playchess2earn.chess.kyc.dto.KycApproveDto
import com.playchess2earn.chess.kyc.dto.toAdminDto
import com.playchess2earn.chess.kyc.dto.toDto
import com.playchess2earn.chess.shared.event.KycDecidedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.shared.util.ImageSniffer
import com.playchess2earn.chess.user.User
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.UUID
import javax.imageio.ImageIO

/**
 * Collecting two photographs, sending them to a person, and recording what that
 * person decided.
 *
 * There is no identity provider behind this. A human reads the documents and
 * says yes or no, which is why the review window is copy rather than a deadline
 * and why the rejection reason is free text: it is one person writing to
 * another about why a photograph could not be read.
 */
@Service
class KycService(
    private val kycVerificationRepository: KycVerificationRepository,
    private val kycDocumentRepository: KycDocumentRepository,
    private val privateFileService: PrivateFileService,
    private val properties: KycProperties,
    private val eventPublisher: ApplicationEventPublisher,
    private val documentFingerprints: KycDocumentFingerprints = KycDocumentFingerprints(properties),
) {
    @Transactional(readOnly = true)
    fun standing(user: User): KycStandingDto = toStanding(latest(user.id!!))

    /**
     * Accepts one photograph, replacing whatever was there of the same kind.
     *
     * A re-upload replaces rather than piles up: a reviewer must never have to
     * work out which of three passport photographs is the current one.
     */
    @Transactional
    fun upload(user: User, kind: KycDocumentKind, file: MultipartFile): KycStandingDto {
        val userId = user.id!!

        kycVerificationRepository.findFirstByUserIdAndStatus(userId, KycVerificationStatus.APPROVED)?.let {
            throw ApiException(HttpStatus.CONFLICT, "Your identity is already verified")
        }

        val open = kycVerificationRepository.findFirstByUserIdAndStatusIn(
            userId,
            KycVerificationStatus.OPEN_STATUSES,
        )

        if (open?.status == KycVerificationStatus.PENDING) {
            throw ApiException(HttpStatus.CONFLICT, "Your documents are being reviewed")
        }

        val stored = validateAndStore(file)

        val verification = open ?: beginDraft(user)
        val verificationId = verification.id!!
        val previous = kycDocumentRepository.findFirstByVerificationIdAndKind(verificationId, kind)

        previous?.let {
            kycDocumentRepository.delete(it)
            kycDocumentRepository.flush()
            deleteQuietly(it.objectKey)
        }

        kycDocumentRepository.save(
            KycDocument(
                verification = verification,
                kind = kind,
                objectKey = privateFileService.upload(
                    key = "kyc/$verificationId/${kind.name.lowercase()}/${UUID.randomUUID()}",
                    bytes = stored.bytes,
                    contentType = stored.contentType,
                ),
                contentType = stored.contentType,
                sizeBytes = stored.bytes.size.toLong(),
                fileName = sanitiseKycFileName(file.originalFilename),
            ),
        )

        return toStanding(kycVerificationRepository.findById(verificationId).orElse(null))
    }

    /**
     * Opens a new draft, already holding the photographs the last rejection accepted.
     *
     * The rejection screen promises that only the document named below needs
     * another photo, so the accepted one travels to the draft instead of being
     * shot again. A photograph the retention sweep already purged has no file
     * left to carry and stays where it is, and the rejected one stays on the
     * old attempt as its record. The old attempt is read before the draft is
     * saved, because afterwards the newest attempt is the draft itself, and the
     * move clears the persistence context, so the new draft is re-read after it.
     */
    private fun beginDraft(user: User): KycVerification {
        val userId = user.id!!
        val rejectedId =
            kycVerificationRepository
                .findFirstByUserIdOrderByCreatedAtDescIdDesc(userId)
                ?.takeIf { it.status == KycVerificationStatus.REJECTED }
                ?.id
        val draft = kycVerificationRepository.save(KycVerification(user = user))

        if (rejectedId == null) {
            return draft
        }

        val draftId = draft.id!!

        kycDocumentRepository.moveAccepted(rejectedId, draftId)

        return kycVerificationRepository.findById(draftId).orElse(draft)
    }

    @Transactional
    fun submit(user: User): KycStandingDto {
        val verification =
            kycVerificationRepository.findFirstByUserIdAndStatusIn(
                user.id!!,
                KycVerificationStatus.OPEN_STATUSES,
            ) ?: throw ApiException(HttpStatus.BAD_REQUEST, "Upload your documents first")

        if (verification.status == KycVerificationStatus.PENDING) {
            throw ApiException(HttpStatus.CONFLICT, "Your documents are being reviewed")
        }

        val kinds = kycDocumentRepository.findAllByVerificationId(verification.id!!).map { it.kind }.toSet()

        if (!kinds.containsAll(KycDocumentKind.entries)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Both a document photo and a selfie are needed")
        }

        val submitted =
            kycVerificationRepository.save(
                verification.copy(status = KycVerificationStatus.PENDING, submittedAt = Date()),
            )

        return toStanding(submitted)
    }

    /**
     * The review queue, already mapped.
     *
     * Mapped here rather than in the controller, and that is not tidiness: the
     * DTO reads the submitter's nickname and e-mail across a lazy association,
     * and a controller doing it works on a detached proxy with no session —
     * which is a LazyInitializationException on every request, not an edge case.
     */
    @Transactional(readOnly = true)
    fun queue(status: KycVerificationStatus): List<KycAdminDto> =
        kycVerificationRepository.findAllByStatusOrderBySubmittedAtAsc(status).map { it.toAdminDto(duplicateOf(it)) }

    /** The other account a suspected duplicate matched, for the reviewer only (EG-844). */
    private fun duplicateOf(verification: KycVerification): Long? =
        verification.documentFingerprint
            ?.takeIf { verification.status == KycVerificationStatus.DUPLICATE_SUSPECTED }
            ?.let { kycVerificationRepository.findApprovedByDocumentFingerprint(it) }
            ?.user
            ?.id

    /**
     * A link an admin can open, once, for a short while.
     *
     * One document per request rather than a URL on every row of the queue: a
     * link to somebody's passport is a credential, and minting eight of them
     * because a list was drawn is not the same act as looking at one.
     */
    @Transactional(readOnly = true)
    fun documentUrl(verificationId: Long, kind: KycDocumentKind): KycDocumentUrlDto {
        val document =
            kycDocumentRepository.findFirstByVerificationIdAndKind(verificationId, kind)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such document")

        val key =
            document.objectKey
                ?: throw ApiException(HttpStatus.GONE, "That document has been deleted under the retention policy")

        val ttl = properties.signedUrlTtl

        return KycDocumentUrlDto(
            url = privateFileService.signedUrl(key, ttl),
            expiresAt = System.currentTimeMillis() + ttl.toMillis(),
            contentType = document.contentType,
        )
    }

    /**
     * Approves a submission whose document the reviewer has read: its country,
     * type and number become a keyed fingerprint (EG-844), and only that is
     * kept. A document another account was already verified with is not
     * approved but held as DUPLICATE_SUSPECTED for a person to decide — the
     * reviewer sees which account, the player only that it is still in review,
     * and the alert `KycDuplicateSuspected` fires while one waits.
     */
    @Transactional
    fun approve(verificationId: Long, adminId: Long, dto: KycApproveDto): KycAdminDto {
        // Before anything is read or written: no pepper, no approvals.
        val fingerprint = documentFingerprints.of(dto.country, dto.documentType, dto.documentNumber)
        val verification = pending(verificationId)

        val match =
            kycVerificationRepository
                .findApprovedByDocumentFingerprint(fingerprint)
                ?.takeIf { it.user.id != verification.user.id }

        if (match != null) {
            val held =
                kycVerificationRepository.save(
                    verification.copy(
                        status = KycVerificationStatus.DUPLICATE_SUSPECTED,
                        reviewedBy = adminId,
                        documentFingerprint = fingerprint,
                    ),
                )

            return held.toAdminDto(duplicateOfUserId = match.user.id)
        }

        verification.documents.forEach {
            kycDocumentRepository.save(
                it.copy(status = KycDocumentStatus.ACCEPTED, rejectionReason = null),
            )
        }

        val approved =
            kycVerificationRepository.save(
                verification.copy(
                    status = KycVerificationStatus.APPROVED,
                    decidedAt = Date(),
                    reviewedBy = adminId,
                    decisionNote = null,
                    documentFingerprint = fingerprint,
                ),
            )

        eventPublisher.publishEvent(KycDecidedEvent(userId = verification.user.id!!, isApproved = true, verificationId = approved.id))

        // Mapped inside the transaction — see [queue].
        return approved.toAdminDto()
    }

    @Transactional
    fun reject(verificationId: Long, adminId: Long, dto: KycRejectDto): KycAdminDto {
        if (dto.isEmpty) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A rejection must name at least one document")
        }

        // A suspected duplicate is decided by rejecting it (EG-844).
        val verification = pending(verificationId, KycVerificationStatus.DUPLICATE_SUSPECTED)

        val reasons =
            mapOf(
                KycDocumentKind.ID_DOCUMENT to dto.idDocumentReason?.takeIf { it.isNotBlank() },
                KycDocumentKind.SELFIE to dto.selfieReason?.takeIf { it.isNotBlank() },
            )

        verification.documents.forEach { document ->
            val reason = reasons[document.kind]

            kycDocumentRepository.save(
                if (reason == null) {
                    document.copy(status = KycDocumentStatus.ACCEPTED, rejectionReason = null)
                } else {
                    document.copy(status = KycDocumentStatus.REJECTED, rejectionReason = reason)
                },
            )
        }

        val rejected =
            kycVerificationRepository.save(
                verification.copy(
                    status = KycVerificationStatus.REJECTED,
                    decidedAt = Date(),
                    reviewedBy = adminId,
                    decisionNote = dto.note?.takeIf { it.isNotBlank() },
                ),
            )

        eventPublisher.publishEvent(KycDecidedEvent(userId = verification.user.id!!, isApproved = false, verificationId = rejected.id))

        return rejected.toAdminDto()
    }

    private fun pending(
        verificationId: Long,
        vararg alsoDecidable: KycVerificationStatus,
    ): KycVerification {
        val verification =
            kycVerificationRepository
                .findById(verificationId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No such submission") }

        if (verification.status != KycVerificationStatus.PENDING && verification.status !in alsoDecidable) {
            throw ApiException(HttpStatus.CONFLICT, "That submission is not waiting for a decision")
        }

        return verification
    }

    private fun latest(userId: Long): KycVerification? = kycVerificationRepository.findStandingAttempt(userId)

    private fun toStanding(verification: KycVerification?): KycStandingDto {
        val documents = verification?.let { kycDocumentRepository.findAllByVerificationId(it.id!!) }.orEmpty()

        val status =
            when (verification?.status) {
                null -> KycStatus.NOT_STARTED
                KycVerificationStatus.DRAFT -> KycStatus.DRAFT
                KycVerificationStatus.PENDING -> KycStatus.IN_REVIEW
                // Not told why: which account matched is the reviewer's to know.
                KycVerificationStatus.DUPLICATE_SUSPECTED -> KycStatus.IN_REVIEW
                KycVerificationStatus.APPROVED -> KycStatus.APPROVED
                KycVerificationStatus.REJECTED -> KycStatus.REJECTED
            }

        return KycStandingDto(
            status = status,
            verified = status == KycStatus.APPROVED,
            submittedAt = verification?.submittedAt?.time,
            decidedAt = verification?.decidedAt?.time,
            reviewEtaHours = properties.reviewEtaHours,
            canSubmit =
                status == KycStatus.DRAFT &&
                    documents.map { it.kind }.toSet().containsAll(KycDocumentKind.entries),
            documents = documents.sortedBy { it.kind }.map { it.toDto() },
            decisionNote = verification?.decisionNote,
            maxDocumentBytes = properties.documentMaxBytes,
            acceptedContentTypes = ACCEPTED_CONTENT_TYPES,
        )
    }

    /**
     * Every check a file passes before a byte of it reaches the bucket, in the
     * order that makes the cheap refusals cheap.
     *
     * The declared type is a claim, so the bytes are sniffed; the sniff can be
     * faked, so the image is decoded; a decoded image can still be a one-pixel
     * thumbnail or a decompression bomb, so it is measured. What comes out is
     * re-encoded, which throws away EXIF — including the GPS coordinates a phone
     * attaches to a photograph and we never asked anybody for.
     */
    private fun validateAndStore(file: MultipartFile): StoredImage {
        if (file.isEmpty) {
            throw ApiException(HttpStatus.BAD_REQUEST, "The file is empty")
        }

        if (file.size > properties.documentMaxBytes) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "A document must be under ${properties.documentMaxBytes / 1024 / 1024} MB",
            )
        }

        val contentType = file.contentType?.lowercase()?.substringBefore(';')?.trim()

        // No PDF (it can carry JavaScript), no SVG (it can carry a script that
        // runs in a reviewer's browser), no HEIC (ImageIO cannot decode it, so
        // accepting it would mean dropping the two guards below for every file).
        //
        // WebP was on this list for the same reason it was on the avatar's and
        // the logo's, and with the same result: ImageIO has no WebP reader
        // either, so a genuine WebP document passed the signature check and was
        // then refused as unreadable. On this endpoint that meant telling
        // somebody their identity papers were corrupt.
        if (contentType == null || contentType !in ACCEPTED_CONTENT_TYPES) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A document must be a JPEG or PNG photo")
        }

        val bytes = file.bytes

        if (!ImageSniffer.looksLike(contentType, bytes)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That file is not the image type it claims to be")
        }

        // Measured from the header, before the decode below: a solid-colour
        // 100000x100000 PNG is under a kilobyte, so it clears the size cap and
        // then asks the JVM for tens of gigabytes on its way to being measured.
        val (width, height) =
            ImageSniffer.dimensions(bytes)
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "That file could not be read as an image")

        val min = properties.documentMinDimension
        val max = properties.documentMaxDimension

        if (width < min || height < min) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "That photo is too small to read — it must be at least ${min}px on each side",
            )
        }

        if (width > max || height > max) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That photo must be at most ${max}x$max")
        }

        // Only now, with the allocation bounded by the cap above, is decoding
        // the whole bitmap safe. The document is flattened to JPEG below, so
        // this one is needed for the work and not only as a check.
        val image =
            runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull()
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "That file could not be read as an image")

        if (!properties.reEncodeDocuments) return StoredImage(bytes, contentType)

        val out = ByteArrayOutputStream()

        // Onto an opaque canvas first: a PNG with transparency writes as black
        // pixels through the JPEG encoder, and a passport photo is not the place
        // to discover that.
        val flattened =
            java.awt.image.BufferedImage(image.width, image.height, java.awt.image.BufferedImage.TYPE_INT_RGB)

        flattened.createGraphics().apply {
            drawImage(image, 0, 0, java.awt.Color.WHITE, null)
            dispose()
        }

        ImageIO.write(flattened, "jpg", out)

        return StoredImage(out.toByteArray(), "image/jpeg")
    }

    private fun deleteQuietly(key: String?) {
        if (key == null) return

        runCatching { privateFileService.delete(key) }
            .onFailure { log.warn("Could not remove a superseded KYC document", it) }
    }

    private data class StoredImage(val bytes: ByteArray, val contentType: String)

    private companion object {
        private val log = LoggerFactory.getLogger(KycService::class.java)

        val ACCEPTED_CONTENT_TYPES = listOf("image/jpeg", "image/png")
    }
}
