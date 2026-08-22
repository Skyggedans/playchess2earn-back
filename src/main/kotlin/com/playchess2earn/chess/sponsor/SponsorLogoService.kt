package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.util.FileUtil
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

/**
 * A brand's logo, checked before it reaches a public bucket.
 *
 * [FileService] is reused **unchanged**. Its only other consumer is the avatar
 * path, and quietly tightening a shipped contract from over here would be an
 * unreviewed behaviour change to a different feature. So every guard lives in
 * this service, and every one of them runs before a byte is written.
 *
 * The guards, in the order they must run:
 *
 *  1. Nothing empty.
 *  2. Nothing over [SponsorProperties.logoMaxBytes] (512 KiB, inside Boot's
 *     1 MB multipart default, so no config change is needed).
 *  3. A declared content type we accept. **No SVG** — blobs are served
 *     public-read from our own origin, and an SVG carrying a `<script>` is then
 *     stored XSS.
 *  4. Magic bytes matching that declaration. `contentType` is supplied by the
 *     client; without this, an HTML file renamed `logo.png` reaches a public
 *     URL under our domain.
 *  5. An actual raster of sane proportions, which is also the cheapest way to
 *     reject a decompression bomb dressed as a logo.
 */
@Service
class SponsorLogoService(
    private val fileService: FileService,
    private val sponsorRepository: SponsorRepository,
    private val guard: SponsorGuard,
    private val properties: SponsorProperties,
    private val auditRepository: SponsorAuditEventRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun upload(slug: String, userId: Long, file: MultipartFile): Sponsor {
        val access = guard.require(slug, userId, SponsorCapability.EDIT_BRAND)

        validate(file)

        val previous = access.sponsor.logoUrl
        val stored = fileService.uploadFile(file)
        val url = fileService.getFileUrl(stored)

        val updated = sponsorRepository.save(access.sponsor.copy(logoUrl = url))

        auditRepository.save(
            SponsorAuditEvent(
                sponsorId = updated.id!!,
                actorUserId = userId,
                action = SponsorAuditEvent.LOGO_UPLOADED,
            ),
        )

        deleteQuietly(previous)

        return updated
    }

    private fun validate(file: MultipartFile) {
        if (file.isEmpty) {
            throw ApiException(HttpStatus.BAD_REQUEST, "The file is empty")
        }

        if (file.size > properties.logoMaxBytes) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "A logo must be under ${properties.logoMaxBytes / 1024} KB",
            )
        }

        val contentType = file.contentType?.lowercase()?.substringBefore(';')?.trim()

        if (contentType == null || contentType !in properties.logoContentTypes) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A logo must be a PNG, JPEG or WebP image")
        }

        val bytes = file.bytes

        if (!looksLike(contentType, bytes)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That file is not the image type it claims to be")
        }

        val image =
            runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull()
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "That file could not be read as an image")

        val max = properties.logoMaxDimension

        if (image.width > max || image.height > max) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A logo must be at most ${max}x$max")
        }

        // A wordmark can be wide and an icon can be square, but nothing sane is
        // a hairline — and a 1x20000 image is a rendering hazard, not a logo.
        val ratio = image.width.toDouble() / image.height.toDouble()

        if (ratio < MIN_RATIO || ratio > MAX_RATIO) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A logo must be between 1:4 and 4:1")
        }
    }

    /** The first bytes really are what [contentType] says they are. */
    private fun looksLike(contentType: String, bytes: ByteArray): Boolean {
        if (bytes.size < HEADER_BYTES) return false

        fun at(index: Int): Int = bytes[index].toInt() and 0xFF

        return when (contentType) {
            "image/png" -> at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47
            "image/jpeg" -> at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF
            "image/webp" ->
                String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"

            else -> false
        }
    }

    /**
     * Removes the blob the brand just replaced.
     *
     * Wrapped, because `FileService.deleteFile` resolves the blob and calls
     * `delete()` on it — which throws when the blob is already gone.
     * `UserService.uploadAvatar` has the same call unguarded; that is a latent
     * bug there, and copying it here would make a successful upload fail on the
     * tidy-up afterwards.
     */
    private fun deleteQuietly(previousUrl: String?) {
        val name = previousUrl?.let(FileUtil::fileNameFromUrl) ?: return

        runCatching { fileService.deleteFile(name) }
            .onFailure { log.warn("Could not remove the previous logo blob {}", name, it) }
    }

    private companion object {
        /** Enough for the longest signature we check (WebP's RIFF....WEBP). */
        const val HEADER_BYTES = 12
        const val MIN_RATIO = 0.25
        const val MAX_RATIO = 4.0
    }
}
