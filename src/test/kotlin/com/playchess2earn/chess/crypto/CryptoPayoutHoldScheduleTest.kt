package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.schedulers.CryptoPayoutHoldSchedule
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStanding
import com.playchess2earn.chess.shared.kyc.KycStandingPort
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.util.Date

/**
 * The payout-hold sweep, which also releases a request still waiting for an
 * identity check that has nothing left to wait for (EG-587).
 *
 * The approval's event is the release's first chance, and it can miss: a
 * request filed while the approval was committing is not there yet when the
 * event looks, and the event does not come again. The sweep is the backstop.
 */
class CryptoPayoutHoldScheduleTest {
    private val withdrawals = WithdrawalRows()
    private val payoutHoldPort = mock(PayoutHoldPort::class.java)
    private val kycStandingPort = mock(KycStandingPort::class.java)

    private val alice = user(1L)
    private val bob = user(2L)

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun schedule(isEnforced: Boolean = true) =
        CryptoPayoutHoldSchedule(
            CryptoWithdrawalService(
                CryptoProperties(networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true))),
                withdrawals.repository,
                mock(MoneyService::class.java),
                payoutHoldPort,
                mock(AutoWithdrawalPauseService::class.java),
                kycStandingPort,
                KycProperties(allowance = KycProperties.Allowance(enforce = isEnforced)),
                mock(CryptoWithdrawalConfirmationService::class.java),
            ),
        )

    private fun filed(
        id: Long,
        owner: User,
        status: CryptoWithdrawalStatus = CryptoWithdrawalStatus.AWAITING_KYC,
    ) {
        withdrawals.rows[id] =
            CryptoWithdrawal(
                id = id,
                user = owner,
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0xdest",
                amount = BigDecimal("100"),
                amountUsd = BigDecimal("100"),
                feeUsd = BigDecimal("1"),
                totalChargeUsd = BigDecimal("100"),
                netAmount = BigDecimal("99"),
                status = status,
            )
    }

    private fun status(id: Long) = withdrawals.rows.getValue(id).status

    @BeforeEach
    fun nobodyVerified() {
        given(kycStandingPort.standingFor(anyLong())).willReturn(KycStanding(KycStatus.IN_REVIEW))
    }

    @Test
    fun `a request still waiting on an account that is already verified is released by the sweep`() {
        // Alice's check passed while her request was being filed; Bob's is
        // still with a reviewer.
        given(kycStandingPort.standingFor(1L)).willReturn(KycStanding(KycStatus.APPROVED))
        filed(7L, alice)
        filed(8L, bob)

        schedule().release()

        assertThat(status(7L)).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertThat(withdrawals.rows.getValue(7L).kycReleasedAt).isNotNull()
        assertThat(withdrawals.rows.getValue(7L).queuedAt).isNotNull()
        assertThat(status(8L)).`as`("still waiting for its check").isEqualTo(CryptoWithdrawalStatus.AWAITING_KYC)
    }

    @Test
    fun `with the allowance no longer enforced every waiting request is released`() {
        // Switched off, the allowance refuses nothing, so there is nothing to wait for.
        filed(7L, alice)
        filed(8L, bob)

        schedule(isEnforced = false).release()

        assertThat(listOf(status(7L), status(8L))).containsOnly(CryptoWithdrawalStatus.REQUESTED)
    }

    @Test
    fun `one account's failure does not stop the sweep`() {
        given(kycStandingPort.standingFor(anyLong())).willReturn(KycStanding(KycStatus.APPROVED))
        given(payoutHoldPort.hold(1L)).willThrow(IllegalStateException("fair-play is down"))
        filed(7L, alice)
        filed(8L, bob)

        schedule().release()

        assertThat(status(7L)).`as`("left waiting, for the next sweep").isEqualTo(CryptoWithdrawalStatus.AWAITING_KYC)
        assertThat(status(8L)).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
    }

    @Test
    fun `the sweep still releases a timed hold that has run out`() {
        withdrawals.rows[9L] =
            CryptoWithdrawal(
                id = 9L,
                user = alice,
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0xdest",
                amount = BigDecimal("100"),
                amountUsd = BigDecimal("100"),
                feeUsd = BigDecimal("1"),
                totalChargeUsd = BigDecimal("100"),
                netAmount = BigDecimal("99"),
                status = CryptoWithdrawalStatus.REQUESTED,
                holdReason = "Reputation band",
                autoApproveAfter = Date(System.currentTimeMillis() - 1_000),
            )
        given(withdrawals.repository.findAllByStatusAndAutoApproveAfterLessThanEqual(nn(any(CryptoWithdrawalStatus::class.java)), nn(any(Date::class.java))))
            .willReturn(listOf(withdrawals.rows.getValue(9L)))

        schedule().release()

        assertThat(status(9L)).isEqualTo(CryptoWithdrawalStatus.APPROVED)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
