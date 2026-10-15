package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.KycDecidedEvent
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStanding
import com.playchess2earn.chess.shared.kyc.KycStandingPort
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.math.BigDecimal
import java.time.Duration
import java.util.Date

/**
 * A withdrawal filed past the no-verification allowance waits for the identity
 * check with its money reserved, and goes out by itself the moment the check
 * passes (EG-587): by the rules a request filed then would have met.
 */
class CryptoKycReleaseListenerTest {
    private val withdrawals = WithdrawalRows()
    private val moneyService = mock(MoneyService::class.java)
    private val payoutHoldPort = mock(PayoutHoldPort::class.java)
    private val kycStandingPort = mock(KycStandingPort::class.java)

    private val alice = user(1L)
    private val bob = user(2L)
    private val carol = user(3L)

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun service(
        autoApprove: String = "0",
        isEthEnabled: Boolean = true,
    ) = CryptoWithdrawalService(
        CryptoProperties(
            networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = isEthEnabled)),
            withdrawal =
                CryptoProperties.Withdrawal(
                    autoApproveThresholdUsd = BigDecimal(autoApprove),
                    feeUsd = BigDecimal("1.00"),
                    minAmountUsd = BigDecimal("5.00"),
                ),
        ),
        withdrawals.repository,
        moneyService,
        payoutHoldPort,
        mock(AutoWithdrawalPauseService::class.java),
        kycStandingPort,
        KycProperties(allowance = KycProperties.Allowance(enforce = true)),
        mock(CryptoWithdrawalConfirmationService::class.java),
    )

    private fun listener(
        autoApprove: String = "0",
        isEthEnabled: Boolean = true,
    ) = CryptoKycReleaseListener(service(autoApprove, isEthEnabled))

    /** A request of [owner] waiting for the check, $100 reserved for it. */
    private fun waiting(
        id: Long,
        owner: User,
    ): CryptoWithdrawal {
        val row =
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
                status = CryptoWithdrawalStatus.AWAITING_KYC,
            )

        withdrawals.rows[id] = row

        return row
    }

    private fun verified(vararg users: User) {
        users.forEach { given(kycStandingPort.standingFor(it.id!!)).willReturn(KycStanding(KycStatus.APPROVED)) }
    }

    private fun approved(owner: User) = KycDecidedEvent(userId = owner.id!!, isApproved = true, verificationId = 30L + owner.id!!)

    private fun row(id: Long) = withdrawals.rows.getValue(id)

    private fun assertNow(
        stamp: Date?,
        before: Long,
    ) {
        assertThat(stamp).isNotNull()
        assertThat(stamp!!.time).isBetween(before, System.currentTimeMillis())
    }

    @BeforeEach
    fun notVerifiedYet() {
        // The port answers non-null by contract.
        given(kycStandingPort.standingFor(anyLong())).willReturn(KycStanding(KycStatus.IN_REVIEW))
    }

    @Test
    fun `an approval releases the waiting request by create's rules`() {
        // Under the $1,000 auto-approve threshold, as each request is. Alice has
        // nothing in her way; Bob is under a fair-play review; Carol's payouts
        // are held on a 48-hour term.
        verified(alice, bob, carol)
        waiting(7L, alice)
        waiting(8L, bob)
        waiting(9L, carol)
        given(payoutHoldPort.hold(2L)).willReturn(PayoutHold("A fair-play review", null))
        given(payoutHoldPort.hold(3L)).willReturn(PayoutHold("Reputation band", Duration.ofHours(48)))

        val before = System.currentTimeMillis()

        listOf(alice, bob, carol).forEach { listener(autoApprove = "1000").onKycDecided(approved(it)) }

        // Nothing in the way: approved at once, as it would have been when filed.
        assertThat(row(7L).status).isEqualTo(CryptoWithdrawalStatus.APPROVED)
        assertNow(row(7L).approvedAt, before)
        assertThat(row(7L).queuedAt).`as`("it never waited in the queue").isNull()
        assertThat(row(7L).approvedBy).`as`("nobody approved it; the check did").isNull()

        // A hold with no term: into the queue for a person, and the look begins now.
        assertThat(row(8L).status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertThat(row(8L).holdReason).isEqualTo("A fair-play review")
        assertThat(row(8L).autoApproveAfter).isNull()
        assertNow(row(8L).reviewStartedAt, before)
        assertNow(row(8L).queuedAt, before)
        assertThat(row(8L).approvedAt).isNull()

        // A hold on a term: into the queue on its clock, which starts now.
        assertThat(row(9L).status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertThat(row(9L).holdReason).isEqualTo("Reputation band")
        assertThat(row(9L).autoApproveAfter!!.time).isBetween(before + Duration.ofHours(48).toMillis(), System.currentTimeMillis() + Duration.ofHours(48).toMillis())
        assertThat(row(9L).reviewStartedAt).`as`("a term is not a review").isNull()
        assertNow(row(9L).queuedAt, before)

        // The money was reserved when the request was filed; the release moves none.
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `with nothing to auto-approve it the released request joins the end of the queue`() {
        // Auto-approve off, as it ships: the request waits for an admin, from
        // the moment it was released rather than from when it was filed.
        verified(alice)
        waiting(7L, alice)

        val before = System.currentTimeMillis()

        listener(autoApprove = "0").onKycDecided(approved(alice))

        assertThat(row(7L).status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertNow(row(7L).queuedAt, before)
        assertThat(row(7L).approvedAt).isNull()
        assertThat(row(7L).holdReason).isNull()
        assertThat(row(7L).reviewStartedAt).isNull()
        assertThat(row(7L).isCancellable).`as`("still the owner's to call back").isTrue()
    }

    @Test
    fun `a network switched off since the filing leaves the released request for an admin`() {
        // Nothing would send it, so it does not approve itself into a queue
        // nobody drains; an admin decides.
        verified(alice)
        waiting(7L, alice)

        listener(autoApprove = "1000", isEthEnabled = false).onKycDecided(approved(alice))

        assertThat(row(7L).status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)
        assertThat(row(7L).approvedAt).isNull()
        assertThat(row(7L).queuedAt).isNotNull()
    }

    @Test
    fun `a rejection releases nothing`() {
        // The request keeps waiting: the owner can retake the check or cancel.
        waiting(7L, alice)

        listener(autoApprove = "1000").onKycDecided(KycDecidedEvent(userId = 1L, isApproved = false, verificationId = 31L))

        assertThat(row(7L).status).isEqualTo(CryptoWithdrawalStatus.AWAITING_KYC)
        assertThat(row(7L).kycReleasedAt).isNull()
        verify(withdrawals.repository, never()).findByIdForUpdate(anyLong())
        verify(withdrawals.repository, never()).save(nn(any(CryptoWithdrawal::class.java)))
        verifyNoInteractions(moneyService, payoutHoldPort)
    }

    @Test
    fun `an approval the account does not show yet releases nothing`() {
        // The release asks the account's standing again rather than trusting
        // the event, so the event cannot release more than the check passed.
        waiting(7L, alice)

        listener(autoApprove = "1000").onKycDecided(approved(alice))

        assertThat(row(7L).status).isEqualTo(CryptoWithdrawalStatus.AWAITING_KYC)
        verify(withdrawals.repository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `a request already released is not touched twice`() {
        // The event delivered again — a resubmission — finds nothing waiting.
        verified(alice, bob)
        waiting(7L, alice)

        listener().onKycDecided(approved(alice))

        val released = row(7L)

        listener().onKycDecided(approved(alice))

        assertThat(row(7L)).isSameAs(released)

        // A request the list still showed as waiting, but that its owner
        // cancelled before the lock was granted, stays cancelled: the release
        // decides on the row as read under its lock.
        val stale = waiting(8L, bob)

        withdrawals.rows[8L] = stale.copy(status = CryptoWithdrawalStatus.CANCELLED, cancelledAt = Date())
        given(withdrawals.repository.findAllByUserIdAndStatus(2L, CryptoWithdrawalStatus.AWAITING_KYC)).willReturn(listOf(stale))

        listener().onKycDecided(approved(bob))

        assertThat(row(8L).status).isEqualTo(CryptoWithdrawalStatus.CANCELLED)
        assertThat(row(8L).kycReleasedAt).isNull()
        verify(withdrawals.repository, times(1)).save(nn(any(CryptoWithdrawal::class.java)))
        verify(withdrawals.repository).findByIdForUpdate(8L)
    }

    @Test
    fun `kycReleasedAt is stamped`() {
        // On every way out of the wait: approved at once, or into the queue,
        // held or not. It is what "Continue withdrawal" opens from.
        verified(alice, bob, carol)
        waiting(7L, alice)
        waiting(8L, bob)
        waiting(9L, carol)
        given(payoutHoldPort.hold(2L)).willReturn(PayoutHold("A fair-play review", null))

        val before = System.currentTimeMillis()

        listener(autoApprove = "1000").onKycDecided(approved(alice))
        listener(autoApprove = "1000").onKycDecided(approved(bob))
        listener(autoApprove = "0").onKycDecided(approved(carol))

        listOf(7L, 8L, 9L).forEach { assertNow(row(it).kycReleasedAt, before) }
        assertThat(listOf(7L, 8L, 9L).map { row(it).status })
            .containsExactly(CryptoWithdrawalStatus.APPROVED, CryptoWithdrawalStatus.REQUESTED, CryptoWithdrawalStatus.REQUESTED)
        assertThat(service().view(row(7L)).kycReleasedAt).isEqualTo(row(7L).kycReleasedAt!!.time)
    }

    @Test
    fun `a release that fails is not swallowed`() {
        // The failure leaves the event's publication incomplete, so the release
        // is tried again; a listener that caught it would leave only the sweep.
        verified(alice)
        waiting(7L, alice)
        given(payoutHoldPort.hold(1L)).willThrow(IllegalStateException("fair-play is down"))

        assertThatThrownBy { listener().onKycDecided(approved(alice)) }
            .isInstanceOf(IllegalStateException::class.java)

        assertThat(row(7L).status).isEqualTo(CryptoWithdrawalStatus.AWAITING_KYC)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
