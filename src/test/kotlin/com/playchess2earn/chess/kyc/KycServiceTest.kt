package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.kyc.dto.KycApproveDto
import com.playchess2earn.chess.kyc.dto.KycRejectDto
import com.playchess2earn.chess.shared.event.KycDecidedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.mock.web.MockMultipartFile
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.Optional
import javax.imageio.ImageIO

class KycServiceTest {
    // The standing rule is the repository's default method; it runs, over the stubs.
    private val kycVerificationRepository = mock(KycVerificationRepository::class.java, CALLS_REAL_METHODS)
    private val kycDocumentRepository = mock(KycDocumentRepository::class.java)
    private val privateFileService = mock(PrivateFileService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private val properties = KycProperties(documentFingerprintPepper = "test-pepper-not-a-secret")

    private val service =
        KycService(
            kycVerificationRepository,
            kycDocumentRepository,
            privateFileService,
            properties,
            eventPublisher,
        )

    /** A real, decodable JPEG — every guard past the declared type opens the file. */
    private fun photo(width: Int = 800, height: Int = 600): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)

        image.createGraphics().apply {
            color = Color.GRAY
            fillRect(0, 0, width, height)
            dispose()
        }

        val out = ByteArrayOutputStream()

        ImageIO.write(image, "jpg", out)

        return out.toByteArray()
    }

    private fun upload(bytes: ByteArray = photo(), contentType: String = "image/jpeg") =
        MockMultipartFile("file", "doc.jpg", contentType, bytes)

    private fun verification(
        id: Long = 7L,
        status: KycVerificationStatus,
        documents: MutableList<KycDocument> = mutableListOf(),
    ) = KycVerification(id = id, user = user, status = status, documents = documents,
        submittedAt = if (status == KycVerificationStatus.PENDING) Date() else null)

    private fun document(
        verification: KycVerification,
        kind: KycDocumentKind,
        key: String? = "kyc/7/x/abc",
    ) = KycDocument(
        id = kind.ordinal + 1L,
        verification = verification,
        kind = kind,
        objectKey = key,
        contentType = "image/jpeg",
        sizeBytes = 1024,
    )

    @BeforeEach
    fun setUp() {
        // Standing in for the identity Hibernate assigns on insert: the service
        // reads the id straight back to key the object store under it.
        given(kycVerificationRepository.save(nn(any(KycVerification::class.java))))
            .willAnswer { invocation ->
                val saved = invocation.getArgument<KycVerification>(0)

                if (saved.id != null) {
                    saved
                } else {
                    KycVerification(
                        id = 7L,
                        user = saved.user,
                        status = saved.status,
                        submittedAt = saved.submittedAt,
                        decidedAt = saved.decidedAt,
                        reviewedBy = saved.reviewedBy,
                        decisionNote = saved.decisionNote,
                        purgedAt = saved.purgedAt,
                        documents = saved.documents,
                    )
                }
            }
        given(kycDocumentRepository.save(nn(any(KycDocument::class.java))))
            .willAnswer { it.getArgument<KycDocument>(0) }
        given(privateFileService.upload(anyString(), nn(any(ByteArray::class.java)), anyString()))
            .willAnswer { it.getArgument<String>(0) }
    }

    @Test
    fun `an account that has never submitted has a standing, not an absence`() {
        val standing = service.standing(user)

        assertThat(standing.status).isEqualTo(KycStatus.NOT_STARTED)
        assertThat(standing.verified).isFalse()
        assertThat(standing.documents).isEmpty()
        assertThat(standing.canSubmit).isFalse()
    }

    @Test
    fun `a first upload opens an attempt`() {
        val captor = ArgumentCaptor.forClass(KycVerification::class.java)

        given(kycVerificationRepository.findById(anyLong()))
            .willReturn(Optional.of(verification(status = KycVerificationStatus.DRAFT)))

        service.upload(user, KycDocumentKind.SELFIE, upload())

        verify(kycVerificationRepository).save(nn(captor.capture()))

        assertThat(captor.value.status).isEqualTo(KycVerificationStatus.DRAFT)
    }

    @Test
    fun `an upload after a rejection moves the accepted documents to the new draft`() {
        val rejected = verification(id = 5L, status = KycVerificationStatus.REJECTED)

        given(kycVerificationRepository.findFirstByUserIdOrderByCreatedAtDescIdDesc(anyLong())).willReturn(rejected)
        given(kycVerificationRepository.findById(anyLong()))
            .willReturn(Optional.of(verification(status = KycVerificationStatus.DRAFT)))

        service.upload(user, KycDocumentKind.ID_DOCUMENT, upload())

        verify(kycDocumentRepository).moveAccepted(5L, 7L)
    }

    @Test
    fun `an upload with no previous attempt moves nothing`() {
        given(kycVerificationRepository.findById(anyLong()))
            .willReturn(Optional.of(verification(status = KycVerificationStatus.DRAFT)))

        service.upload(user, KycDocumentKind.SELFIE, upload())

        verify(kycDocumentRepository, never()).moveAccepted(anyLong(), anyLong())
    }

    @Test
    fun `a second upload of one kind replaces the first and takes its file with it`() {
        // A reviewer must never have to work out which of three passport
        // photographs is the current one.
        val open = verification(status = KycVerificationStatus.DRAFT)
        val previous = document(open, KycDocumentKind.SELFIE, key = "kyc/7/selfie/old")

        given(
            kycVerificationRepository.findFirstByUserIdAndStatusIn(anyLong(), nn(any())),
        ).willReturn(open)
        given(kycDocumentRepository.findFirstByVerificationIdAndKind(anyLong(), nn(any())))
            .willReturn(previous)
        given(kycVerificationRepository.findById(anyLong())).willReturn(Optional.of(open))

        service.upload(user, KycDocumentKind.SELFIE, upload())

        verify(kycDocumentRepository).delete(previous)
        verify(privateFileService).delete("kyc/7/selfie/old")
    }

    private fun storedFileName(original: String?): String? {
        given(kycVerificationRepository.findById(anyLong()))
            .willReturn(Optional.of(verification(status = KycVerificationStatus.DRAFT)))

        service.upload(user, KycDocumentKind.SELFIE, MockMultipartFile("file", original, "image/jpeg", photo()))

        val captor = ArgumentCaptor.forClass(KycDocument::class.java)

        verify(kycDocumentRepository, atLeastOnce()).save(nn(captor.capture()))

        return captor.allValues.last().fileName
    }

    @Test
    fun `the file name is kept without its path or control characters, capped at 120`() {
        assertThat(storedFileName("C:\\Users\\john\\passport\u0007_john.jpg")).isEqualTo("passport_john.jpg")
        assertThat(storedFileName("../../etc/photo.jpg")).isEqualTo("photo.jpg")
        assertThat(storedFileName("a".repeat(300) + ".jpg")).hasSize(120)
    }

    @Test
    fun `a blank file name is stored as none`() {
        assertThat(storedFileName("  ")).isNull()
    }

    @Test
    fun `a verified account is not asked to prove itself again`() {
        given(
            kycVerificationRepository.findFirstByUserIdAndStatus(anyLong(), nn(any())),
        ).willReturn(verification(status = KycVerificationStatus.APPROVED))

        assertThatThrownBy { service.upload(user, KycDocumentKind.SELFIE, upload()) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("already verified")

        verify(privateFileService, never()).upload(anyString(), nn(any(ByteArray::class.java)), anyString())
    }

    @Test
    fun `an account already in review cannot swap its documents underneath a reviewer`() {
        given(
            kycVerificationRepository.findFirstByUserIdAndStatusIn(anyLong(), nn(any())),
        ).willReturn(verification(status = KycVerificationStatus.PENDING))

        assertThatThrownBy { service.upload(user, KycDocumentKind.SELFIE, upload()) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("being reviewed")
    }

    @Test
    fun `submission waits for both photographs`() {
        val open = verification(status = KycVerificationStatus.DRAFT)

        given(kycVerificationRepository.findFirstByUserIdAndStatusIn(anyLong(), nn(any()))).willReturn(open)
        given(kycDocumentRepository.findAllByVerificationId(anyLong()))
            .willReturn(listOf(document(open, KycDocumentKind.SELFIE)))

        assertThatThrownBy { service.submit(user) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Both a document photo and a selfie")
    }

    @Test
    fun `submitting both photographs sends the attempt for review`() {
        val open = verification(status = KycVerificationStatus.DRAFT)
        val captor = ArgumentCaptor.forClass(KycVerification::class.java)

        given(kycVerificationRepository.findFirstByUserIdAndStatusIn(anyLong(), nn(any()))).willReturn(open)
        given(kycDocumentRepository.findAllByVerificationId(anyLong()))
            .willReturn(KycDocumentKind.entries.map { document(open, it) })

        service.submit(user)

        verify(kycVerificationRepository).save(nn(captor.capture()))

        assertThat(captor.value.status).isEqualTo(KycVerificationStatus.PENDING)
        assertThat(captor.value.submittedAt).isNotNull()
    }

    @Test
    fun `a rejection has to name a document`() {
        // A refusal that names nothing produces a re-upload of the same photo.
        assertThatThrownBy { service.reject(7L, 9L, KycRejectDto()) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("must name at least one document")
    }

    @Test
    fun `a rejection marks the named document and accepts the other`() {
        val pending = verification(status = KycVerificationStatus.PENDING)

        pending.documents.addAll(KycDocumentKind.entries.map { document(pending, it) })

        given(kycVerificationRepository.findById(7L)).willReturn(Optional.of(pending))

        val captor = ArgumentCaptor.forClass(KycDocument::class.java)

        service.reject(7L, 9L, KycRejectDto(idDocumentReason = "The number is not readable"))

        verify(kycDocumentRepository, org.mockito.Mockito.times(2)).save(nn(captor.capture()))

        val byKind = captor.allValues.associateBy { it.kind }

        assertThat(byKind[KycDocumentKind.ID_DOCUMENT]?.status).isEqualTo(KycDocumentStatus.REJECTED)
        assertThat(byKind[KycDocumentKind.ID_DOCUMENT]?.rejectionReason).isEqualTo("The number is not readable")
        assertThat(byKind[KycDocumentKind.SELFIE]?.status).isEqualTo(KycDocumentStatus.ACCEPTED)
        assertThat(byKind[KycDocumentKind.SELFIE]?.rejectionReason).isNull()
    }

    @Test
    fun `a decision announces itself exactly once`() {
        val pending = verification(status = KycVerificationStatus.PENDING)

        given(kycVerificationRepository.findById(7L)).willReturn(Optional.of(pending))

        service.approve(7L, 9L, KycApproveDto(country = "DE", documentType = KycIdDocumentType.PASSPORT, documentNumber = "C01X00T47"))

        verify(eventPublisher).publishEvent(KycDecidedEvent(userId = 1L, isApproved = true, verificationId = 7L))
    }

    @Test
    fun `an attempt nobody is waiting on cannot be decided`() {
        given(kycVerificationRepository.findById(7L))
            .willReturn(Optional.of(verification(status = KycVerificationStatus.DRAFT)))

        assertThatThrownBy { service.approve(7L, 9L, KycApproveDto(country = "DE", documentType = KycIdDocumentType.PASSPORT, documentNumber = "C01X00T47")) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("not waiting for a decision")
    }
}
