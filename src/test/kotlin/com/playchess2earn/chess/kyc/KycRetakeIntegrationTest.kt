package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.kyc.dto.KycRejectDto
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.mock.web.MockMultipartFile
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Date
import javax.imageio.ImageIO

/**
 * A retake after a rejection keeps the photograph the reviewer accepted
 * (EG-583).
 *
 * The rejection screen says only the document named below needs another
 * photo. The first upload after it opens a fresh draft, which used to be
 * empty: the accepted photograph stayed on the rejected attempt and the
 * player had to shoot it again before the set could go.
 */
class KycRetakeIntegrationTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var verifications: KycVerificationRepository

    @Autowired private lateinit var documents: KycDocumentRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val files = mock(PrivateFileService::class.java)
    private lateinit var service: KycService
    private lateinit var retention: KycRetentionService
    private lateinit var user: User

    @BeforeEach
    fun setUp() {
        val properties = KycProperties()

        service = KycService(verifications, documents, files, properties, mock(ApplicationEventPublisher::class.java))
        retention = KycRetentionService(verifications, documents, files, properties)
        given(files.upload(anyString(), any(ByteArray::class.java) ?: ByteArray(0), anyString()))
            .willAnswer { it.getArgument<String>(0) }
        user = users.save(User(email = "kyc-retake@example.com", nickname = "kycretake", roles = listOf(UserRole.USER)))
    }

    @Test
    fun `a retake carries the accepted photo into the new draft and the set can be submitted`() {
        val rejected = rejectedOverId()
        val acceptedKey = documents.findFirstByVerificationIdAndKind(rejected, KycDocumentKind.SELFIE)!!.objectKey

        val standing = service.upload(user(), KycDocumentKind.ID_DOCUMENT, photo())
        settle()

        assertThat(standing.status).isEqualTo(KycStatus.DRAFT)
        assertThat(standing.documents.map { it.kind }).containsExactlyInAnyOrder(*KycDocumentKind.entries.toTypedArray())
        assertThat(standing.canSubmit).isTrue()

        val draft = verifications.findFirstByUserIdAndStatusIn(user.id!!, KycVerificationStatus.OPEN_STATUSES)!!
        val carried = documents.findFirstByVerificationIdAndKind(draft.id!!, KycDocumentKind.SELFIE)!!

        assertThat(carried.status).isEqualTo(KycDocumentStatus.ACCEPTED)
        assertThat(carried.objectKey).isEqualTo(acceptedKey)
        assertThat(service.submit(user()).status).isEqualTo(KycStatus.IN_REVIEW)
    }

    @Test
    fun `a purged photo is not carried`() {
        val rejected = rejectedOverId()

        retention.purgeExpired(Date(System.currentTimeMillis() + 30L * 24 * 3600 * 1000))
        settle()

        val standing = service.upload(user(), KycDocumentKind.ID_DOCUMENT, photo())
        settle()

        assertThat(standing.documents.map { it.kind }).containsExactly(KycDocumentKind.ID_DOCUMENT)
        assertThat(standing.canSubmit).isFalse()
        assertThat(documents.findAllByVerificationId(rejected)).hasSize(2)
    }

    @Test
    fun `the rejected attempt keeps its rejected photo as its record`() {
        val rejected = rejectedOverId()

        service.upload(user(), KycDocumentKind.ID_DOCUMENT, photo())
        settle()

        val kept = documents.findAllByVerificationId(rejected)

        assertThat(kept).hasSize(1)
        assertThat(kept.single().kind).isEqualTo(KycDocumentKind.ID_DOCUMENT)
        assertThat(kept.single().status).isEqualTo(KycDocumentStatus.REJECTED)
        assertThat(kept.single().rejectionReason).isEqualTo("The document is cut off")
    }

    @Test
    fun `purging the rejected attempt leaves the carried photo and its file alone`() {
        val rejected = rejectedOverId()
        val acceptedKey = documents.findFirstByVerificationIdAndKind(rejected, KycDocumentKind.SELFIE)!!.objectKey!!

        service.upload(user(), KycDocumentKind.ID_DOCUMENT, photo())
        settle()

        retention.purgeExpired(Date(System.currentTimeMillis() + 30L * 24 * 3600 * 1000))
        settle()

        val draft = verifications.findFirstByUserIdAndStatusIn(user.id!!, KycVerificationStatus.OPEN_STATUSES)!!
        val carried = documents.findFirstByVerificationIdAndKind(draft.id!!, KycDocumentKind.SELFIE)!!

        assertThat(carried.objectKey).isEqualTo(acceptedKey)
        assertThat(carried.purgedAt).isNull()
        verify(files, never()).delete(acceptedKey)
    }

    /** Uploads both photos, submits, and rejects the ID only; returns the rejected attempt's id. */
    private fun rejectedOverId(): Long {
        service.upload(user(), KycDocumentKind.ID_DOCUMENT, photo())
        service.upload(user(), KycDocumentKind.SELFIE, photo())
        settle()
        service.submit(user())
        settle()

        val pending = verifications.findFirstByUserIdAndStatusIn(user.id!!, KycVerificationStatus.OPEN_STATUSES)!!

        service.reject(pending.id!!, 99L, KycRejectDto(idDocumentReason = "The document is cut off"))
        settle()

        return pending.id!!
    }

    private fun user(): User = users.findById(user.id!!).get()

    private fun photo(): MockMultipartFile {
        val image = BufferedImage(800, 600, BufferedImage.TYPE_INT_RGB)

        image.createGraphics().apply {
            color = Color.GRAY
            fillRect(0, 0, 800, 600)
            dispose()
        }

        val out = ByteArrayOutputStream()

        ImageIO.write(image, "jpg", out)

        return MockMultipartFile("file", "doc.jpg", "image/jpeg", out.toByteArray())
    }

    private fun settle() {
        entityManager.flush()
        entityManager.clear()
    }
}
