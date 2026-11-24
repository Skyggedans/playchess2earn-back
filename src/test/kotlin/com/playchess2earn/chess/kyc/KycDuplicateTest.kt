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
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import java.util.Date
import java.util.Optional

/**
 * One verified person, one account (EG-844): the document a reviewer approves
 * is kept as a keyed fingerprint, never as its number, and a second account
 * showing the same document is held for a person to look at rather than
 * approved.
 */
class KycDuplicateTest {
    private val kycVerificationRepository = mock(KycVerificationRepository::class.java, CALLS_REAL_METHODS)
    private val kycDocumentRepository = mock(KycDocumentRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
    private val other = User(id = 2L, email = "o@example.com", nickname = "o", roles = listOf(UserRole.USER))

    private val pepper = "test-pepper-not-a-secret"

    private fun service(pepper: String = this.pepper) =
        KycService(
            kycVerificationRepository,
            kycDocumentRepository,
            mock(PrivateFileService::class.java),
            KycProperties(documentFingerprintPepper = pepper),
            eventPublisher,
        )

    private val passport = KycApproveDto(country = "de", documentType = KycIdDocumentType.PASSPORT, documentNumber = "c01x 00t47")

    private fun pending(owner: User = user, id: Long = 7L) =
        KycVerification(id = id, user = owner, status = KycVerificationStatus.PENDING, submittedAt = Date())

    private fun saved(): KycVerification {
        val captor = ArgumentCaptor.forClass(KycVerification::class.java)

        verify(kycVerificationRepository).save(captor.capture())

        return captor.value
    }

    @BeforeEach
    fun setUp() {
        given(kycVerificationRepository.save(nn(any(KycVerification::class.java))))
            .willAnswer { it.getArgument<KycVerification>(0) }
        given(kycVerificationRepository.findById(7L)).willReturn(Optional.of(pending()))
    }

    @Test
    fun `the fingerprint ignores case, spaces and dashes but not the country or the type`() {
        val fingerprints = KycDocumentFingerprints(KycProperties(documentFingerprintPepper = pepper))
        val one = fingerprints.of("DE", KycIdDocumentType.PASSPORT, "C01X00T47")

        assertThat(fingerprints.of("de", KycIdDocumentType.PASSPORT, " c01x-00t 47 ")).isEqualTo(one)
        assertThat(fingerprints.of("AT", KycIdDocumentType.PASSPORT, "C01X00T47")).isNotEqualTo(one)
        assertThat(fingerprints.of("DE", KycIdDocumentType.ID_CARD, "C01X00T47")).isNotEqualTo(one)
        // HMAC-SHA256, hex: nothing of the number survives in it.
        assertThat(one).matches("[0-9a-f]{64}").doesNotContain("C01X00T47".lowercase())
    }

    @Test
    fun `a different pepper gives a different fingerprint, so the table alone proves nothing`() {
        val a = KycDocumentFingerprints(KycProperties(documentFingerprintPepper = "a")).of("DE", KycIdDocumentType.PASSPORT, "1")
        val b = KycDocumentFingerprints(KycProperties(documentFingerprintPepper = "b")).of("DE", KycIdDocumentType.PASSPORT, "1")

        assertThat(a).isNotEqualTo(b)
    }

    @Test
    fun `an approval stores the fingerprint and never the number`() {
        given(kycVerificationRepository.findApprovedByDocumentFingerprint(anyString())).willReturn(null)

        service().approve(7L, 9L, passport)

        val row = saved()

        assertThat(row.status).isEqualTo(KycVerificationStatus.APPROVED)
        assertThat(row.documentFingerprint).matches("[0-9a-f]{64}")
        assertThat(row.toString()).doesNotContain("C01X00T47").doesNotContain("c01x 00t47")
        verify(eventPublisher).publishEvent(KycDecidedEvent(userId = 1L, isApproved = true, verificationId = 7L))
    }

    @Test
    fun `a document another account was verified with is held as a suspected duplicate`() {
        val fingerprint = KycDocumentFingerprints(KycProperties(documentFingerprintPepper = pepper)).of("DE", KycIdDocumentType.PASSPORT, "C01X00T47")

        given(kycVerificationRepository.findApprovedByDocumentFingerprint(fingerprint))
            .willReturn(
                KycVerification(
                    id = 3L,
                    user = other,
                    status = KycVerificationStatus.APPROVED,
                    submittedAt = Date(),
                    decidedAt = Date(),
                    documentFingerprint = fingerprint,
                ),
            )

        val result = service().approve(7L, 9L, passport)
        val row = saved()

        assertThat(row.status).isEqualTo(KycVerificationStatus.DUPLICATE_SUSPECTED)
        assertThat(row.documentFingerprint).isEqualTo(fingerprint)
        assertThat(row.decidedAt).`as`("nothing is decided yet").isNull()
        assertThat(row.reviewedBy).isEqualTo(9L)
        // The reviewer sees which account; the player is told nothing.
        assertThat(result.duplicateOfUserId).isEqualTo(2L)
        verify(eventPublisher, never()).publishEvent(nn(any(KycDecidedEvent::class.java)))
    }

    @Test
    fun `the same document on the same account is not a duplicate of itself`() {
        // A retake after a rejection keeps the account's own earlier fingerprint
        // out of the comparison: only another account's approval counts.
        val fingerprint = KycDocumentFingerprints(KycProperties(documentFingerprintPepper = pepper)).of("DE", KycIdDocumentType.PASSPORT, "C01X00T47")

        given(kycVerificationRepository.findApprovedByDocumentFingerprint(fingerprint))
            .willReturn(
                KycVerification(id = 3L, user = user, status = KycVerificationStatus.APPROVED, decidedAt = Date(), documentFingerprint = fingerprint),
            )

        service().approve(7L, 9L, passport)

        assertThat(saved().status).isEqualTo(KycVerificationStatus.APPROVED)
    }

    @Test
    fun `a player held as a duplicate reads as in review`() {
        given(kycVerificationRepository.findFirstByUserIdAndStatus(anyLong(), nn(any())))
            .willReturn(null)
        given(kycVerificationRepository.findFirstByUserIdAndStatusIn(anyLong(), nn(any())))
            .willReturn(KycVerification(id = 7L, user = user, status = KycVerificationStatus.DUPLICATE_SUSPECTED, submittedAt = Date()))

        assertThat(KycStandingAdapter(kycVerificationRepository).standingFor(1L).status).isEqualTo(KycStatus.IN_REVIEW)
        assertThat(service().standing(user).status).isEqualTo(KycStatus.IN_REVIEW)
    }

    @Test
    fun `a suspected duplicate cannot be approved past the match, only rejected`() {
        given(kycVerificationRepository.findById(7L))
            .willReturn(Optional.of(pending().copy(status = KycVerificationStatus.DUPLICATE_SUSPECTED, documentFingerprint = "f".repeat(64))))

        assertThatThrownBy { service().approve(7L, 9L, passport) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("statusCode", HttpStatus.CONFLICT)

        given(kycDocumentRepository.save(nn(any(KycDocument::class.java)))).willAnswer { it.getArgument<KycDocument>(0) }

        service().reject(7L, 9L, KycRejectDto(idDocumentReason = "Already verified on another account"))

        assertThat(saved().status).isEqualTo(KycVerificationStatus.REJECTED)
    }

    @Test
    fun `without a pepper nothing is approved, rather than fingerprinted with a guessable key`() {
        assertThatThrownBy { service(pepper = "").approve(7L, 9L, passport) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("statusCode", HttpStatus.SERVICE_UNAVAILABLE)

        verify(kycVerificationRepository, never()).save(nn(any(KycVerification::class.java)))
    }

    @Test
    fun `a number that is empty once normalised is refused`() {
        assertThatThrownBy { service().approve(7L, 9L, passport.copy(documentNumber = " - ")) }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("statusCode", HttpStatus.BAD_REQUEST)
    }
}
