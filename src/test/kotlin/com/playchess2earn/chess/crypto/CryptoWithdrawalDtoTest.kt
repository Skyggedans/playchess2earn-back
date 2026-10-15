package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.crypto.dto.toDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStandingPort
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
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
        approvedAt: Date? = null,
        completedAt: Date? = null,
        cancelledAt: Date? = null,
        reviewStartedAt: Date? = null,
        kycReleasedAt: Date? = null,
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
        approvedAt = approvedAt,
        completedAt = completedAt,
        cancelledAt = cancelledAt,
        reviewStartedAt = reviewStartedAt,
        kycReleasedAt = kycReleasedAt,
    )

    @Test
    fun `the broadcast moment is what the sent step is dated by`() {
        val sentAt = Date(1_700_000_000_000)

        assertThat(withdrawal(status = CryptoWithdrawalStatus.PROCESSING, submittedAt = sentAt).toDto(reviewEtaHours = 2).submittedAt)
            .isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `a request waiting on a person reads as under review`() {
        val dto = withdrawal(holdReason = "Fair-play review in progress").toDto(reviewEtaHours = 2)

        assertThat(dto.underReview).isTrue()
        assertThat(dto.heldUntil).isNull()
    }

    @Test
    fun `the reason a request is held never leaves the server`() {
        // A hold reason can name a fair-play review, and the engine's output is
        // never public. "Someone is looking" is the whole of what is shareable.
        val dto = withdrawal(holdReason = "Collusion signal on address graph").toDto(reviewEtaHours = 2)

        assertThat(dto.toString()).doesNotContain("Collusion")
    }

    @Test
    fun `a timed hold reports its clock instead of a review`() {
        // A reputation-band hold is a term ("withdrawals held 48h"), not a
        // person reading the account, so it says when it ends.
        val until = Date(1_700_000_000_000)
        val dto = withdrawal(holdReason = "Reputation band", autoApproveAfter = until).toDto(reviewEtaHours = 2)

        assertThat(dto.underReview).isFalse()
        assertThat(dto.heldUntil).isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `a finished request that was once held reports no live wait`() {
        // A hold that stood when the request was decided stays on the row. Read
        // as a live wait, it would draw "Talk to a human" or "Held until …" on a
        // request that is over.
        listOf(CryptoWithdrawalStatus.CANCELLED, CryptoWithdrawalStatus.REJECTED, CryptoWithdrawalStatus.COMPLETED).forEach { status ->
            val reviewed = withdrawal(status = status, holdReason = "Fair-play review in progress").toDto(reviewEtaHours = 2)
            val timed =
                withdrawal(status = status, holdReason = "Reputation band", autoApproveAfter = Date(1_700_000_000_000)).toDto(reviewEtaHours = 2)

            assertThat(reviewed.underReview).describedAs("$status under review").isFalse()
            assertThat(timed.underReview).describedAs("$status under review on a clock").isFalse()
            assertThat(timed.heldUntil).describedAs("$status held until").isNull()
        }
    }

    @Test
    fun `only a request waiting for a person can report a wait on a hold`() {
        // Approved or sent, it is past every hold; waiting for the identity
        // check, it has had no hold looked at yet.
        CryptoWithdrawalStatus.entries.filter { it != CryptoWithdrawalStatus.REQUESTED }.forEach { status ->
            val dto =
                withdrawal(status = status, holdReason = "Reputation band", autoApproveAfter = Date(1_700_000_000_000)).toDto(reviewEtaHours = 2)
            val reviewed = withdrawal(status = status, holdReason = "Fair-play review in progress").toDto(reviewEtaHours = 2)

            assertThat(dto.heldUntil).describedAs("$status held until").isNull()
            assertThat(reviewed.underReview).describedAs("$status under review").isFalse()
        }
    }

    @Test
    fun `a queued request under review still says so`() {
        val reviewed =
            withdrawal(holdReason = "Fair-play review in progress", reviewStartedAt = Date(1_700_000_000_000)).toDto(reviewEtaHours = 2)
        val timed = withdrawal(holdReason = "Reputation band", autoApproveAfter = Date(1_700_000_000_000)).toDto(reviewEtaHours = 2)

        assertThat(reviewed.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertThat(reviewed.underReview).isTrue()
        assertThat(reviewed.heldUntil).isNull()
        assertThat(timed.underReview).isFalse()
        assertThat(timed.heldUntil).isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `a payout the chain refused says what the chain said`() {
        // The status screen was saying "no reason was recorded" over a row that
        // recorded one: a failure writes failureReason, never rejectionReason.
        val dto =
            withdrawal(status = CryptoWithdrawalStatus.FAILED, failureReason = "On-chain transaction reverted").toDto(reviewEtaHours = 2)

        assertThat(dto.failureReason).isEqualTo("On-chain transaction reverted")
        assertThat(dto.rejectionReason).isNull()
    }

    @Test
    fun `an ordinary queued request is neither held nor sent`() {
        val dto = withdrawal().toDto(reviewEtaHours = 2)

        assertThat(dto.underReview).isFalse()
        assertThat(dto.heldUntil).isNull()
        assertThat(dto.submittedAt).isNull()
        assertThat(dto.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
    }

    @Test
    fun `every transition time serialises as a bare integer and a missing one as null`() {
        val dto =
            withdrawal(
                approvedAt = Date(1_700_000_001_000),
                completedAt = Date(1_700_000_002_000),
                cancelledAt = Date(1_700_000_003_000),
                reviewStartedAt = Date(1_700_000_004_000),
                kycReleasedAt = Date(1_700_000_005_000),
            ).toDto(reviewEtaHours = 2)

        val json = ObjectMapper().valueToTree<JsonNode>(dto)

        listOf(
            "approvedAt" to 1_700_000_001_000,
            "completedAt" to 1_700_000_002_000,
            "cancelledAt" to 1_700_000_003_000,
            "reviewStartedAt" to 1_700_000_004_000,
            "kycReleasedAt" to 1_700_000_005_000,
        ).forEach { (field, millis) ->
            assertThat(json[field].isIntegralNumber).describedAs("$field is a bare integer").isTrue()
            assertThat(json[field].asLong()).describedAs(field).isEqualTo(millis)
        }

        val untouched = ObjectMapper().valueToTree<JsonNode>(withdrawal().toDto(reviewEtaHours = 2))

        listOf("approvedAt", "completedAt", "cancelledAt", "reviewStartedAt", "kycReleasedAt").forEach {
            assertThat(untouched[it].isNull).describedAs("$it is null").isTrue()
        }
    }

    @Test
    fun `every withdrawal says on the wire whether it can still be cancelled`() {
        // The client never re-derives the rule; it draws the button from this.
        val queued = ObjectMapper().valueToTree<JsonNode>(withdrawal().toDto(reviewEtaHours = 2))
        val sent = ObjectMapper().valueToTree<JsonNode>(withdrawal(status = CryptoWithdrawalStatus.PROCESSING).toDto(reviewEtaHours = 2))

        assertThat(queued["cancellable"].isBoolean).describedAs("cancellable is a JSON boolean").isTrue()
        assertThat(queued["cancellable"].asBoolean()).isTrue()
        assertThat(sent["cancellable"].asBoolean()).isFalse()
    }

    @Test
    fun `the review ETA is the configured one, on every row the service shows`() {
        val service =
            CryptoWithdrawalService(
                CryptoProperties(withdrawal = CryptoProperties.Withdrawal(reviewEtaHours = 6)),
                mock(CryptoWithdrawalRepository::class.java),
                mock(MoneyService::class.java),
                mock(PayoutHoldPort::class.java),
                mock(AutoWithdrawalPauseService::class.java),
                mock(KycStandingPort::class.java),
                KycProperties(),
                mock(CryptoWithdrawalConfirmationService::class.java),
            )

        assertThat(service.views(listOf(withdrawal(), withdrawal())).map { it.reviewEtaHours }).containsExactly(6, 6)
        assertThat(service.view(withdrawal()).reviewEtaHours).isEqualTo(6)
        assertThat(CryptoProperties.Withdrawal().reviewEtaHours).isEqualTo(2)
    }
}
