package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.kyc.dto.KycDocumentUrlDto
import com.playchess2earn.chess.kyc.dto.toAdminDto
import com.playchess2earn.chess.kyc.dto.toDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Date

/**
 * What must never reach a log line.
 *
 * The same shape as CryptoWithdrawalDtoTest's redaction assertions, for a
 * stronger case: a signed URL here is a five-minute bearer credential to a
 * photograph of somebody's passport.
 */
class KycDtoTest {
    private val user = User(id = 1L, email = "someone@example.com", nickname = "someone", roles = listOf(UserRole.USER))

    private fun verification() =
        KycVerification(id = 7L, user = user, status = KycVerificationStatus.PENDING, submittedAt = Date())

    private fun document(verification: KycVerification) =
        KycDocument(
            id = 1L,
            verification = verification,
            kind = KycDocumentKind.ID_DOCUMENT,
            objectKey = "kyc/7/id_document/2f9a-secret-key",
            contentType = "image/jpeg",
            sizeBytes = 2048,
        )

    @Test
    fun `a signed URL never reaches a toString`() {
        val dto = KycDocumentUrlDto(
            url = "https://storage.googleapis.com/private/kyc/7/id?X-Goog-Signature=deadbeef",
            expiresAt = 1_700_000_000_000,
            contentType = "image/jpeg",
        )

        assertThat(dto.toString()).doesNotContain("X-Goog-Signature")
        assertThat(dto.toString()).doesNotContain("storage.googleapis.com")
    }

    @Test
    fun `an object key never leaves the server`() {
        // The key is how a file is reached. A client that has one has a handle
        // on a passport photograph that outlives every check around it.
        val verification = verification()
        val document = document(verification)

        assertThat(document.toDto().toString()).doesNotContain("2f9a-secret-key")
        assertThat(document.toAdminDto().toString()).doesNotContain("2f9a-secret-key")
    }

    @Test
    fun `an admin listing does not print an e-mail address`() {
        val verification = verification()

        verification.documents.add(document(verification))

        assertThat(verification.toAdminDto().toString()).doesNotContain("someone@example.com")
    }

    @Test
    fun `a purged document says the file is gone rather than pretending it is there`() {
        val verification = verification()
        val purged = document(verification).copy(objectKey = null, purgedAt = Date())

        assertThat(purged.toAdminDto().isAvailable).isFalse()
    }

    @Test
    fun `the owner's own name for the photo rides on both views`() {
        val verification = verification()
        val named =
            KycDocument(
                id = 2L,
                verification = verification,
                kind = KycDocumentKind.SELFIE,
                objectKey = "kyc/7/selfie/abc",
                contentType = "image/jpeg",
                sizeBytes = 2048,
                fileName = "passport.jpg",
            )

        assertThat(named.toDto().fileName).isEqualTo("passport.jpg")
        assertThat(named.toAdminDto().fileName).isEqualTo("passport.jpg")
    }
}
