package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.util.Date

class KycRetentionServiceTest {
    private val kycVerificationRepository = mock(KycVerificationRepository::class.java)
    private val kycDocumentRepository = mock(KycDocumentRepository::class.java)
    private val privateFileService = mock(PrivateFileService::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private val service =
        KycRetentionService(kycVerificationRepository, kycDocumentRepository, privateFileService, KycProperties())

    private fun verification(status: KycVerificationStatus, purgedAt: Date? = null) =
        KycVerification(
            id = 7L,
            user = user,
            status = status,
            decidedAt = Date(0),
            purgedAt = purgedAt,
        )

    private fun document(verification: KycVerification, key: String? = "kyc/7/id_document/abc") =
        KycDocument(
            id = 1L,
            verification = verification,
            kind = KycDocumentKind.ID_DOCUMENT,
            objectKey = key,
            contentType = "image/jpeg",
            sizeBytes = 1024,
        )

    private fun due(status: KycVerificationStatus, vararg found: KycVerification) {
        given(
            kycVerificationRepository.findAllByStatusAndDecidedAtBeforeAndPurgedAtIsNull(
                nn(org.mockito.ArgumentMatchers.eq(status)),
                nn(any(Date::class.java)),
            ),
        ).willReturn(found.toList())
    }

    @BeforeEach
    fun setUp() {
        given(kycVerificationRepository.save(nn(any(KycVerification::class.java))))
            .willAnswer { it.getArgument<KycVerification>(0) }
        given(kycDocumentRepository.save(nn(any(KycDocument::class.java))))
            .willAnswer { it.getArgument<KycDocument>(0) }
        due(KycVerificationStatus.APPROVED)
        due(KycVerificationStatus.REJECTED)
    }

    @Test
    fun `a purge forgets the file name with the file`() {
        // passport_john_smith.jpg is personal data in its own right.
        val verification = verification(KycVerificationStatus.APPROVED)

        due(KycVerificationStatus.APPROVED, verification)
        given(kycDocumentRepository.findAllByVerificationId(anyLong()))
            .willReturn(
                listOf(
                    KycDocument(
                        id = 1L,
                        verification = verification,
                        kind = KycDocumentKind.ID_DOCUMENT,
                        objectKey = "kyc/7/id_document/abc",
                        contentType = "image/jpeg",
                        sizeBytes = 1024,
                        fileName = "passport_john_smith.jpg",
                    ),
                ),
            )

        val documents = ArgumentCaptor.forClass(KycDocument::class.java)

        service.purgeExpired()

        verify(kycDocumentRepository).save(nn(documents.capture()))

        assertThat(documents.value.fileName).isNull()
    }

    @Test
    fun `a purge takes the photograph and leaves the decision`() {
        // The record that a person verified this account on this date is the
        // thing the collection was justified by, and it outlives the file.
        val verification = verification(KycVerificationStatus.APPROVED)

        due(KycVerificationStatus.APPROVED, verification)
        given(kycDocumentRepository.findAllByVerificationId(anyLong()))
            .willReturn(listOf(document(verification)))

        val documents = ArgumentCaptor.forClass(KycDocument::class.java)
        val verifications = ArgumentCaptor.forClass(KycVerification::class.java)

        assertThat(service.purgeExpired()).isEqualTo(1)

        verify(privateFileService).delete("kyc/7/id_document/abc")
        verify(kycDocumentRepository).save(nn(documents.capture()))
        verify(kycVerificationRepository).save(nn(verifications.capture()))

        assertThat(documents.value.objectKey).isNull()
        assertThat(documents.value.purgedAt).isNotNull()
        assertThat(verifications.value.status).isEqualTo(KycVerificationStatus.APPROVED)
        assertThat(verifications.value.decidedAt).isNotNull()
        assertThat(verifications.value.purgedAt).isNotNull()
    }

    @Test
    fun `an undecided submission is never swept`() {
        // Its window has not started: there is still a person who may look.
        assertThat(service.purgeExpired()).isEqualTo(0)

        verify(privateFileService, never()).delete(anyString())
    }

    @Test
    fun `a purge is safe to run twice`() {
        val verification = verification(KycVerificationStatus.REJECTED)

        due(KycVerificationStatus.REJECTED, verification)
        given(kycDocumentRepository.findAllByVerificationId(anyLong()))
            .willReturn(listOf(document(verification, key = null)))

        service.purgeExpired()

        // Nothing to remove the second time round, and nothing throws.
        verify(privateFileService, never()).delete(anyString())
    }

    @Test
    fun `a blob that is already gone does not stop the sweep`() {
        val verification = verification(KycVerificationStatus.APPROVED)

        due(KycVerificationStatus.APPROVED, verification)
        given(kycDocumentRepository.findAllByVerificationId(anyLong()))
            .willReturn(listOf(document(verification)))
        willThrow(RuntimeException("gone")).given(privateFileService).delete(anyString())

        assertThat(service.purgeExpired()).isEqualTo(1)

        // The row is still cleared: a storage failure must not leave the
        // database claiming a file exists that nobody can reach.
        verify(kycDocumentRepository).save(nn(any(KycDocument::class.java)))
    }

    @Test
    fun `closing an account destroys everything it uploaded, decided or not`() {
        val open = verification(KycVerificationStatus.DRAFT)

        given(kycVerificationRepository.findAllByUserId(1L)).willReturn(listOf(open))
        given(kycDocumentRepository.findAllByVerificationId(anyLong()))
            .willReturn(listOf(document(open)))

        assertThat(service.eraseFor(1L)).isEqualTo(1)

        verify(privateFileService).delete("kyc/7/id_document/abc")
    }
}
