package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.util.Date

/**
 * A request waiting for a person knows its place in the payout queue (EG-586),
 * counted across every user's requests by the time each joined the queue.
 * Against Postgres, because the count is a query.
 */
class CryptoWithdrawalQueueTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var withdrawals: CryptoWithdrawalRepository

    private lateinit var service: CryptoWithdrawalService
    private lateinit var alice: User
    private lateinit var bob: User

    @BeforeEach
    fun setUp() {
        alice = users.save(User(email = "eg586-a@example.com", nickname = "eg586a", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "eg586-b@example.com", nickname = "eg586b", roles = listOf(UserRole.USER)))
        service =
            CryptoWithdrawalService(
                CryptoProperties(),
                withdrawals,
                mock(MoneyService::class.java),
                mock(PayoutHoldPort::class.java),
                mock(AutoWithdrawalPauseService::class.java),
                mock(com.playchess2earn.chess.shared.kyc.KycStandingPort::class.java),
                KycProperties(),
                mock(CryptoWithdrawalConfirmationService::class.java),
            )
    }

    @Test
    fun `the position counts every unheld request queued before it, across users`() {
        val first = filed(alice, queuedAt = at(1))
        val second = filed(bob, queuedAt = at(2))
        val third = filed(alice, queuedAt = at(3))

        assertThat(positions(first, second, third)).containsExactly(1, 2, 3)
    }

    @Test
    fun `a held request has no position and pushes nobody back`() {
        val held = filed(bob, queuedAt = at(1), holdReason = "review")
        val timed = filed(bob, queuedAt = at(2), holdReason = "band", autoApproveAfter = at(100))
        val waiting = filed(alice, queuedAt = at(3))

        assertThat(positions(held, timed, waiting)).containsExactly(null, null, 1)
    }

    @Test
    fun `a request queued at the same moment as another still gets its own place`() {
        val one = filed(alice, queuedAt = at(1))
        val two = filed(bob, queuedAt = at(1))

        val (a, b) = positions(one, two)

        assertThat(listOf(a, b)).containsExactlyInAnyOrder(1, 2)
        assertThat(a).isLessThan(b)
    }

    @Test
    fun `an approved or settled withdrawal has no position`() {
        val approved = filed(alice, queuedAt = at(1), status = CryptoWithdrawalStatus.APPROVED)
        val completed = filed(alice, queuedAt = at(2), status = CryptoWithdrawalStatus.COMPLETED)
        val awaiting = filed(alice, queuedAt = at(3), status = CryptoWithdrawalStatus.AWAITING_KYC)
        val unstamped = filed(alice, queuedAt = null)

        assertThat(positions(approved, completed, awaiting, unstamped)).containsExactly(null, null, null, null)
    }

    @Test
    fun `the admin queue lists the oldest request first`() {
        val newest = filed(alice, queuedAt = at(30))
        val oldest = filed(bob, queuedAt = at(10))
        val middle = filed(alice, queuedAt = at(20))

        assertThat(service.pending(CryptoWithdrawalStatus.REQUESTED).map { it.id })
            .containsExactly(oldest.id, middle.id, newest.id)
        assertThat(newest.id).isNotNull()
    }

    private fun positions(vararg rows: CryptoWithdrawal): List<Int?> = service.views(rows.toList()).map { it.queuePosition }

    private fun at(minute: Long) = Date(BASE + minute * 60_000)

    private fun filed(
        owner: User,
        queuedAt: Date?,
        status: CryptoWithdrawalStatus = CryptoWithdrawalStatus.REQUESTED,
        holdReason: String? = null,
        autoApproveAfter: Date? = null,
    ): CryptoWithdrawal =
        withdrawals.saveAndFlush(
            CryptoWithdrawal(
                user = owner,
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F",
                amount = AMOUNT,
                amountUsd = AMOUNT,
                feeUsd = BigDecimal.ONE,
                totalChargeUsd = AMOUNT,
                netAmount = AMOUNT.subtract(BigDecimal.ONE),
                status = status,
                holdReason = holdReason,
                autoApproveAfter = autoApproveAfter,
                queuedAt = queuedAt,
            ),
        )

    private companion object {
        val AMOUNT: BigDecimal = BigDecimal("50")
        const val BASE = 1_760_000_000_000L
    }
}
