package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.kyc.KycDocument
import com.playchess2earn.chess.kyc.KycDocumentKind
import com.playchess2earn.chess.kyc.KycDocumentStatus
import com.playchess2earn.chess.kyc.KycVerification
import com.playchess2earn.chess.kyc.KycVerificationStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.Date

/**
 * `copy()` has to carry every column (EG-586): a transition that dropped a
 * timeline stamp would erase the history the status panel reads.
 */
class CryptoWithdrawalCopyTest {
    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    @Test
    fun `a later transition keeps every timeline stamp`() {
        val stamps = (1L..6L).map { Date(1_700_000_000_000 + it * 1000) }
        val withdrawal =
            CryptoWithdrawal(
                user = user,
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0xdest",
                amount = BigDecimal("100"),
                amountUsd = BigDecimal("100"),
                feeUsd = BigDecimal("1"),
                totalChargeUsd = BigDecimal("100"),
                netAmount = BigDecimal("99"),
                approvedAt = stamps[0],
                completedAt = stamps[1],
                cancelledAt = stamps[2],
                reviewStartedAt = stamps[3],
                queuedAt = stamps[4],
                kycReleasedAt = stamps[5],
            )

        val next = withdrawal.copy(status = CryptoWithdrawalStatus.COMPLETED)

        assertThat(next.status).isEqualTo(CryptoWithdrawalStatus.COMPLETED)
        assertThat(next.approvedAt).isEqualTo(stamps[0])
        assertThat(next.completedAt).isEqualTo(stamps[1])
        assertThat(next.cancelledAt).isEqualTo(stamps[2])
        assertThat(next.reviewStartedAt).isEqualTo(stamps[3])
        assertThat(next.queuedAt).isEqualTo(stamps[4])
        assertThat(next.kycReleasedAt).isEqualTo(stamps[5])
    }

    @Test
    fun `a KYC document copy keeps its file name`() {
        val verification =
            KycVerification(id = 7L, user = user, status = KycVerificationStatus.PENDING, submittedAt = Date())
        val document =
            KycDocument(
                id = 1L,
                verification = verification,
                kind = KycDocumentKind.ID_DOCUMENT,
                contentType = "image/jpeg",
                sizeBytes = 2048,
                fileName = "passport.jpg",
            )

        assertThat(document.copy(status = KycDocumentStatus.ACCEPTED).fileName).isEqualTo("passport.jpg")
    }
}
