package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.toDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.Date

/**
 * What a withdrawal tells its own owner.
 *
 * The status screen draws a timeline from these fields, and one of them is a
 * deliberate omission: a hold can be a fair-play review, so the DTO says that a
 * request is being looked at and never says why.
 */
class CryptoWithdrawalDtoTest {
    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun withdrawal(
        status: CryptoWithdrawalStatus = CryptoWithdrawalStatus.REQUESTED,
        holdReason: String? = null,
        autoApproveAfter: Date? = null,
        submittedAt: Date? = null,
        failureReason: String? = null,
    ) = CryptoWithdrawal(
        id = 42L,
        user = user,
        network = CryptoNetwork.TRX,
        token = CryptoToken.USDT,
        toAddress = "TQrY8m",
        amount = BigDecimal("50.00"),
        amountUsd = BigDecimal("50.00"),
        feeUsd = BigDecimal("1.00"),
        totalChargeUsd = BigDecimal("50.00"),
        netAmount = BigDecimal("49.00"),
        status = status,
        holdReason = holdReason,
        autoApproveAfter = autoApproveAfter,
        submittedAt = submittedAt,
        failureReason = failureReason,
    )

    @Test
    fun `the broadcast moment is what the sent step is dated by`() {
        val sentAt = Date(1_700_000_000_000)

        assertThat(withdrawal(status = CryptoWithdrawalStatus.PROCESSING, submittedAt = sentAt).toDto().submittedAt)
            .isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `a request waiting on a person reads as under review`() {
        val dto = withdrawal(holdReason = "Fair-play review in progress").toDto()

        assertThat(dto.underReview).isTrue()
        assertThat(dto.heldUntil).isNull()
    }

    @Test
    fun `the reason a request is held never leaves the server`() {
        // A hold reason can name a fair-play review, and the engine's output is
        // never public. "Someone is looking" is the whole of what is shareable.
        val dto = withdrawal(holdReason = "Collusion signal on address graph").toDto()

        assertThat(dto.toString()).doesNotContain("Collusion")
    }

    @Test
    fun `a timed hold reports its clock instead of a review`() {
        // A reputation-band hold is a term ("withdrawals held 48h"), not a
        // person reading the account, so it says when it ends.
        val until = Date(1_700_000_000_000)
        val dto = withdrawal(holdReason = "Reputation band", autoApproveAfter = until).toDto()

        assertThat(dto.underReview).isFalse()
        assertThat(dto.heldUntil).isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `a payout the chain refused says what the chain said`() {
        // The status screen was saying "no reason was recorded" over a row that
        // recorded one: a failure writes failureReason, never rejectionReason.
        val dto =
            withdrawal(status = CryptoWithdrawalStatus.FAILED, failureReason = "On-chain transaction reverted").toDto()

        assertThat(dto.failureReason).isEqualTo("On-chain transaction reverted")
        assertThat(dto.rejectionReason).isNull()
    }

    @Test
    fun `an ordinary queued request is neither held nor sent`() {
        val dto = withdrawal().toDto()

        assertThat(dto.underReview).isFalse()
        assertThat(dto.heldUntil).isNull()
        assertThat(dto.submittedAt).isNull()
        assertThat(dto.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
    }
}
