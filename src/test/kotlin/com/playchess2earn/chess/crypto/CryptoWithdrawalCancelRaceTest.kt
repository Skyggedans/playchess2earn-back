package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

/**
 * The owner's cancel against an admin's approve, and against a second cancel,
 * on one withdrawal at once (EG-585).
 *
 * A cancel hands the reserve back the moment it commits. An approve that saved
 * its copy over it would send money that is already back in available; a cancel
 * that saved over an approve would give back money that is about to be sent;
 * and two cancels that both read REQUESTED would give it back twice. The row
 * lock is what orders them: whichever comes second reads what the first
 * committed.
 *
 * The harness is `CryptoWithdrawalDecisionRaceTest`'s: Postgres, the service
 * under its own `@Transactional` through the proxy Spring would put around it,
 * the first side holding its transaction until the other is parked behind a
 * lock or done.
 *
 * Each withdrawal is [AMOUNT] out of a balance of [FUNDED], reserved as a filing
 * reserves it: available down and pending up by the amount.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CryptoWithdrawalCancelRaceTest : PostgresRepositoryTest() {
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
        user = users.save(User(email = "eg585@example.com", nickname = "eg585", roles = listOf(UserRole.USER)))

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
    fun `an approve that waits on a cancel moves no money and approves nothing`() {
        val withdrawal = requested()

        val race = race(first = { cancel(withdrawal) }, rival = { service().approve(withdrawal, APPROVER) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat((race.rival.exceptionOrNull() as? ApiException)?.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)

        val row = row(withdrawal)

        assertThat(row["status"]).isEqualTo(CryptoWithdrawalStatus.CANCELLED.name)
        assertThat(row["approved_at"]).`as`("approved_at").isNull()
        assertThat(row["cancelled_at"]).`as`("cancelled_at").isNotNull()
        assertReleasedOnce()
        assertThat(
            JdbcTemplate(dataSource).queryForObject("select count(*) from balance_transactions where user_id = ?", Int::class.java, user.id),
        ).`as`("ledger rows").isZero()
    }

    @Test
    fun `a cancel that waits on an approve is refused and leaves the money reserved`() {
        val withdrawal = requested()

        val race = race(first = { service().approve(withdrawal, APPROVER) }, rival = { cancel(withdrawal) })

        assertThat(race.first.exceptionOrNull()).isNull()

        val refusal = race.rival.exceptionOrNull() as? CodedApiException

        assertThat(refusal?.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(refusal?.code).isEqualTo(ApiErrorCode.WITHDRAWAL_NOT_CANCELLABLE)

        val row = row(withdrawal)

        assertThat(row["status"]).isEqualTo(CryptoWithdrawalStatus.APPROVED.name)
        assertThat(row["cancelled_at"]).`as`("cancelled_at").isNull()
        assertStillReserved()
    }

    @Test
    fun `a second cancel that waits on the first is refused and the money comes back once`() {
        // Two taps on the button, or two tabs.
        val withdrawal = requested()

        val race = race(first = { cancel(withdrawal) }, rival = { cancel(withdrawal) })

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat((race.rival.exceptionOrNull() as? CodedApiException)?.code).isEqualTo(ApiErrorCode.WITHDRAWAL_NOT_CANCELLABLE)

        assertThat(row(withdrawal)["status"]).isEqualTo(CryptoWithdrawalStatus.CANCELLED.name)
        assertReleasedOnce()
    }

    /** The service as Spring wires it, over the real repositories and money, with nothing holding the payout. */
    private fun service(): CryptoWithdrawalService =
        transactional(
            CryptoWithdrawalService(
                cryptoProperties = CryptoProperties(),
                cryptoWithdrawalRepository = withdrawals,
                moneyService = money,
                payoutHoldPort =
                    object : PayoutHoldPort {
                        override fun hold(userId: Long): PayoutHold? = null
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

    private fun cancel(withdrawal: Long) = service().cancel(user, withdrawal)

    /** A hand-filed withdrawal of [AMOUNT] waiting for an admin, its money reserved in the same transaction, as a filing does. */
    private fun requested(): Long =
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
                    ),
                ).id!!
        }

    private fun row(withdrawal: Long): Map<String, Any?> =
        JdbcTemplate(dataSource).queryForMap(
            "select status, approved_at, cancelled_at from crypto_withdrawals where id = ?",
            withdrawal,
        )

    /** The reserve handed back exactly once: available is what was funded, and nothing is pending. */
    private fun assertReleasedOnce() {
        val balance = balances.findByUserIdAndCurrency(user.id!!, "USD")!!

        assertThat(balance.availableAmount).`as`("available").isEqualByComparingTo(FUNDED)
        assertThat(balance.pendingAmount).`as`("pending").isEqualByComparingTo(BigDecimal.ZERO)
    }

    /** The reserve where the filing put it: [AMOUNT] pending, the rest available. */
    private fun assertStillReserved() {
        val balance = balances.findByUserIdAndCurrency(user.id!!, "USD")!!

        assertThat(balance.availableAmount).`as`("available").isEqualByComparingTo(FUNDED.subtract(AMOUNT))
        assertThat(balance.pendingAmount).`as`("pending").isEqualByComparingTo(AMOUNT)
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
        val FUNDED = BigDecimal("200.00")
        val AMOUNT = BigDecimal("100.00")
        val FEE = BigDecimal("1.00")
    }
}
