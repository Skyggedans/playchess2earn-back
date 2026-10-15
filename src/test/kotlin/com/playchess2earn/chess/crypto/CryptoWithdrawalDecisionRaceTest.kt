package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStanding
import com.playchess2earn.chess.shared.kyc.KycStandingPort
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

/**
 * Two decisions on one withdrawal at once: an admin's approve and reject, and
 * the clock's release of a timed hold (EG-581).
 *
 * Nothing serialised them. The withdrawal has no version and none of the three
 * locked its row, so each read it REQUESTED, checked that, and saved a copy of
 * what it had read; the second to commit wrote its copy over the first's:
 *
 * - an approve over a reject that had already handed the money back: the
 *   money refunded, and then sent;
 * - the clock's release over a reject, the same way;
 * - a reject over an approve, from the copy it read before the approve
 *   committed.
 *
 * Against Postgres, with the service under its own `@Transactional` through
 * the proxy Spring would put around it, and pinned as the other race tests
 * are: the first side does its work and holds its transaction until the other
 * is parked behind a lock or done.
 *
 * Each withdrawal is [AMOUNT] out of a balance of [FUNDED], reserved as a
 * filing reserves it: available down and pending up by the amount.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CryptoWithdrawalDecisionRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var withdrawals: CryptoWithdrawalRepository

    @Autowired private lateinit var autoWithdrawals: CryptoAutoWithdrawalRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    private lateinit var money: MoneyService
    private lateinit var user: User

    @BeforeEach
    fun setUp() {
        money = MoneyService(balances, ledger, MoneyProperties())
        user = users.save(User(email = "eg581@example.com", nickname = "eg581", roles = listOf(UserRole.USER)))

        balances.saveAndFlush(UserBalance(user = user, availableAmount = FUNDED))
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        listOf("crypto_withdrawals", "balance_transactions", "user_balances").forEach {
            jdbc.update("delete from $it where user_id = ?", user.id)
        }

        users.delete(user)
    }

    @Test
    fun `an approve that waits on a reject's lock finds the withdrawal rejected and approves nothing`() {
        val withdrawal = requested()

        val race = race(first = { reject(withdrawal) }, rival = { service().approve(withdrawal, APPROVER) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat((race.rival.exceptionOrNull() as? ApiException)?.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat((race.rival.exceptionOrNull() as? ApiException)?.reason).isEqualTo("Withdrawal is not awaiting approval")

        assertThat(row(withdrawal)["status"]).isEqualTo(CryptoWithdrawalStatus.REJECTED.name)
        assertReleasedOnce()
    }

    @Test
    fun `an approve refused by a live hold keeps the hold and the review start on the row`() {
        // The 409 is an exception out of the transaction that wrote them; left
        // to the default rollback rule, neither would have been kept.
        val withdrawal = requested()

        val thrown = runCatching { service(PayoutHold(REVIEW, null)).approve(withdrawal, APPROVER) }.exceptionOrNull()

        assertThat((thrown as? ApiException)?.statusCode).isEqualTo(HttpStatus.CONFLICT)

        val saved =
            JdbcTemplate(dataSource).queryForMap(
                "select status, hold_reason, review_started_at from crypto_withdrawals where id = ?",
                withdrawal,
            )

        assertThat(saved).containsEntry("status", "REQUESTED").containsEntry("hold_reason", REVIEW)
        assertThat(saved["review_started_at"]).`as`("review_started_at").isNotNull()
    }

    @Test
    fun `a reject that waits on an approve releases the money once and leaves it rejected`() {
        // Filed while a review was open, approved once it had cleared: the
        // approve takes the note off. A reject that saved the copy it read
        // before the approve committed would put the note back on.
        val withdrawal = requested(holdReason = REVIEW)

        val race = race(first = { service().approve(withdrawal, APPROVER) }, rival = { reject(withdrawal) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.exceptionOrNull()).isNull()

        assertThat(row(withdrawal).let { listOf(it["status"], it["hold_reason"]) })
            .`as`("the withdrawal's status and hold note")
            .isEqualTo(listOf(CryptoWithdrawalStatus.REJECTED.name, null))
        assertReleasedOnce()
    }

    @Test
    fun `a clock release that waits on a reject releases nothing`() {
        // A timed hold whose term ran out a minute ago, with nothing else in the way.
        val expired = Date(System.currentTimeMillis() - 60_000)
        val withdrawal = requested(holdReason = "Withdrawals are held for 48 hours", autoApproveAfter = expired)

        val race = race(first = { reject(withdrawal) }, rival = { service().releaseExpiredHold(withdrawal) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.getOrNull()).isEqualTo(false)

        assertThat(row(withdrawal)["status"]).isEqualTo(CryptoWithdrawalStatus.REJECTED.name)
        assertReleasedOnce()
    }

    /** The service as Spring wires it, over the real repositories and money, with nothing holding the payout. */
    private fun service(hold: PayoutHold? = null): CryptoWithdrawalService =
        transactional(
            CryptoWithdrawalService(
                cryptoProperties = CryptoProperties(),
                cryptoWithdrawalRepository = withdrawals,
                moneyService = money,
                payoutHoldPort =
                    object : PayoutHoldPort {
                        override fun hold(userId: Long): PayoutHold? = hold
                    },
                autoWithdrawalPauseService = AutoWithdrawalPauseService(autoWithdrawals, ApplicationEventPublisher {}),
                kycStandingPort =
                    object : KycStandingPort {
                        override fun standingFor(userId: Long) = KycStanding(KycStatus.NOT_STARTED)
                    },
                kycProperties = KycProperties(),
                confirmationService = mock(CryptoWithdrawalConfirmationService::class.java),
            ),
            transactionManager,
        )

    private fun reject(withdrawal: Long) = service().reject(withdrawal, REJECTER, "The address is not one this account has used")

    /** A withdrawal of [AMOUNT] waiting for an admin, its money reserved in the same transaction, as a filing does. */
    private fun requested(
        holdReason: String? = null,
        autoApproveAfter: Date? = null,
    ): Long =
        inTransaction {
            money.reserveForWithdrawal(user, AMOUNT)

            withdrawals
                .save(
                    CryptoWithdrawal(
                        user = user,
                        network = CryptoNetwork.ETH,
                        token = CryptoToken.USDT,
                        toAddress = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F",
                        amount = AMOUNT,
                        amountUsd = AMOUNT,
                        feeUsd = FEE,
                        totalChargeUsd = AMOUNT,
                        netAmount = AMOUNT.subtract(FEE),
                        holdReason = holdReason,
                        autoApproveAfter = autoApproveAfter,
                    ),
                ).id!!
        }

    private fun row(withdrawal: Long): Map<String, Any?> =
        JdbcTemplate(dataSource).queryForMap("select status, hold_reason from crypto_withdrawals where id = ?", withdrawal)

    /** The reserve handed back exactly once: available is what was funded, and nothing is pending. */
    private fun assertReleasedOnce() {
        val balance = balances.findByUserIdAndCurrency(user.id!!, "USD")!!

        assertThat(balance.availableAmount).`as`("available").isEqualByComparingTo(FUNDED)
        assertThat(balance.pendingAmount).`as`("pending").isEqualByComparingTo(BigDecimal.ZERO)
    }

    private class Race(
        val first: Result<Any?>,
        val rival: Result<Any?>,
    )

    /**
     * Runs [first] in a transaction of its own and, once it has done its work
     * -- what it wrote flushed, its rows held -- but not committed, [rival] in
     * another. The first commits once the rival is done or parked on a lock:
     * bounded, so a rival that does neither cannot hang the suite.
     */
    private fun race(
        first: () -> Any?,
        rival: () -> Any?,
    ): Race {
        val firstWorked = CountDownLatch(1)
        val rivalDone = AtomicBoolean(false)

        val firstOutcome =
            executor.submit<Any?> {
                inTransaction {
                    first().also {
                        entityManager.flush()
                        firstWorked.countDown()
                        holdUntil { rivalDone.get() || someoneWaitsOnALock() }
                    }
                }
            }

        assertThat(firstWorked.await(10, TimeUnit.SECONDS)).describedAs("the first side did its work").isTrue()

        val rivalOutcome =
            executor.submit<Any?> {
                try {
                    inTransaction { rival() }
                } finally {
                    rivalDone.set(true)
                }
            }

        return Race(
            first = outcome { firstOutcome.get(20, TimeUnit.SECONDS) },
            rival = outcome { rivalOutcome.get(20, TimeUnit.SECONDS) },
        )
    }

    private fun holdUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)

        while (System.nanoTime() < deadline) {
            if (condition()) return

            Thread.sleep(10)
        }
    }

    private fun someoneWaitsOnALock(): Boolean =
        JdbcTemplate(dataSource).queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
            Int::class.java,
        )!! > 0

    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private fun outcome(block: () -> Any?): Result<Any?> =
        try {
            Result.success(block())
        } catch (e: ExecutionException) {
            Result.failure(e.cause!!)
        }

    private companion object {
        const val APPROVER = 9001L
        const val REJECTER = 9002L
        const val REVIEW = "A fair-play review of this account is in progress"
        val FUNDED = BigDecimal("200.00")
        val AMOUNT = BigDecimal("100.00")
        val FEE = BigDecimal("1.00")
    }
}
