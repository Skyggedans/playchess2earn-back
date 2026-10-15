package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.shared.event.AutoWithdrawalPausedEvent
import com.playchess2earn.chess.shared.event.transactional
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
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
 * What a payout's poll found, applied to the withdrawal and its money (EG-582).
 *
 * The processor used to apply it in steps on the copy its tick had listed, each
 * step its own transaction: the money moved, then the status was saved. A save
 * that failed after the money had moved left the row PROCESSING, and the next
 * poll moved the money again: a second settle of the hold, or a second release
 * that made available money out of nothing. Nor did anything check that the
 * row still named the transaction the poll had looked at.
 *
 * Against Postgres, through the transactional proxy Spring puts around the
 * settlement, over the real repositories and money. Each withdrawal is [AMOUNT]
 * out of a balance of [FUNDED], reserved as a filing reserves it (available
 * down and pending up by the amount), and broadcast as [TX_HASH].
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CryptoWithdrawalSettlementTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var withdrawals: CryptoWithdrawalRepository

    @Autowired private lateinit var instructions: CryptoAutoWithdrawalRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)
    private val pauses = mock(AutoWithdrawalPauseService::class.java)
    private val registry = SimpleMeterRegistry()

    private val settlementLog = LoggerFactory.getLogger(CryptoWithdrawalSettlement::class.java) as Logger
    private val appender = ListAppender<ILoggingEvent>()

    private lateinit var money: MoneyService
    private lateinit var user: User

    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        appender.start()
        settlementLog.addAppender(appender)
        money = MoneyService(balances, ledger, MoneyProperties())
        user = users.save(User(email = "eg582@example.com", nickname = "eg582", roles = listOf(UserRole.USER)))

        balances.saveAndFlush(UserBalance(user = user, availableAmount = FUNDED))
    }

    @AfterEach
    fun tearDown() {
        settlementLog.detachAppender(appender)

        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        listOf("crypto_withdrawals", "crypto_auto_withdrawals", "balance_transactions", "user_balances").forEach {
            jdbc.update("delete from $it where user_id = ?", user.id)
        }

        users.delete(user)
    }

    @Test
    fun `a completion seen twice settles the money once`() {
        val id = processing()

        val first = settlement().complete(id, TX_HASH)
        val second = settlement().complete(id, TX_HASH)

        assertBalance(available = FUNDED - AMOUNT, pending = BigDecimal.ZERO)
        assertThat(payouts()).`as`("CRYPTO_WITHDRAWAL ledger rows").isEqualTo(1)
        assertThat(row(id)["status"]).isEqualTo("COMPLETED")
        assertThat(listOf(first, second)).`as`("what each completion did").containsExactly(true, false)

        // A payout that left asks nothing of the instruction that filed it.
        verifyNoInteractions(pauses)
    }

    @Test
    fun `a failure seen twice gives the money back once`() {
        // Filed by hand: the pause service is still asked, and it is the one
        // that does nothing for a manual request (AutoWithdrawalPauseServiceTest).
        val id = processing()

        val first = settlement().fail(id, TX_HASH)
        val second = settlement().fail(id, TX_HASH)

        assertBalance(available = FUNDED, pending = BigDecimal.ZERO)
        assertThat(payouts()).`as`("CRYPTO_WITHDRAWAL ledger rows").isZero()
        assertThat(row(id)).containsEntry("status", "FAILED").containsEntry("failure_reason", "On-chain transaction reverted")
        assertThat(listOf(first, second)).`as`("what each failure did").containsExactly(true, false)

        // Nobody stands in this path: without the pause, the instruction that
        // filed it would file the identical request again next tick.
        val paused = ArgumentCaptor.forClass(CryptoWithdrawal::class.java)
        verify(pauses).pauseIfAutoFiled(nn(paused.capture()), eq(true))
        verifyNoMoreInteractions(pauses)
        assertThat(paused.value.status).isEqualTo(CryptoWithdrawalStatus.FAILED)
    }

    @Test
    fun `an outcome for a transaction the row no longer carries changes nothing`() {
        // One whose transaction died and was put back for a new nonce, and one
        // already sent again on that new nonce: the poll that looked at the old
        // transaction comes in late, with any outcome at all.
        val resent = processing()
        val sentAgain = processing(txHash = NEW_TX_HASH, resendCount = 1)

        assertThat(settlement().resend(resent, TX_HASH)).`as`("the first resend").isTrue()

        val late =
            listOf(resent, sentAgain).flatMap { id ->
                settlement().let { listOf(it.complete(id, TX_HASH), it.fail(id, TX_HASH), it.resend(id, TX_HASH)) }
            }

        assertBalance(available = FUNDED - AMOUNT - AMOUNT, pending = AMOUNT + AMOUNT)
        assertThat(payouts()).`as`("CRYPTO_WITHDRAWAL ledger rows").isZero()
        assertThat(row(resent)).containsEntry("status", "APPROVED").containsEntry("resend_count", 1).containsEntry("tx_hash", null)
        assertThat(
            row(sentAgain),
        ).containsEntry("status", "PROCESSING").containsEntry("resend_count", 1).containsEntry("tx_hash", NEW_TX_HASH)
        assertThat(late).`as`("what each late outcome did").containsOnly(false)
        assertThat(registry.counter(DEAD, "outcome", "resent").count()).isEqualTo(1.0)
        verifyNoInteractions(pauses)
    }

    @Test
    fun `a completion whose status cannot be saved moves no money`() {
        val id = processing()

        val thrown = runCatching { settlement(unsaveable()).complete(id, TX_HASH) }.exceptionOrNull()

        assertBalance(available = FUNDED - AMOUNT, pending = AMOUNT)
        assertThat(payouts()).`as`("CRYPTO_WITHDRAWAL ledger rows").isZero()
        assertThat(row(id)).containsEntry("status", "PROCESSING").containsEntry("tx_hash", TX_HASH)

        // Thrown to the processor, which logs it; the next poll tries again.
        assertThat(thrown).hasMessage(SAVE_REFUSED)
    }

    @Test
    fun `a failure whose status cannot be saved gives no money back`() {
        val id = processing()

        val thrown = runCatching { settlement(unsaveable()).fail(id, TX_HASH) }.exceptionOrNull()

        assertBalance(available = FUNDED - AMOUNT, pending = AMOUNT)
        assertThat(row(id)).containsEntry("status", "PROCESSING").containsEntry("tx_hash", TX_HASH)
        assertThat(thrown).hasMessage(SAVE_REFUSED)
        verifyNoInteractions(pauses)
    }

    @Test
    fun `a failure that waits on a completion still in flight finds it completed and gives nothing back`() {
        // Two ticks at once, on two replicas whose lock lease ran out: one
        // completes the withdrawal and holds its transaction open, the other
        // finds the same transaction reverted. The second waits on the
        // withdrawal's row, not on the balance's, and then sees COMPLETED.
        val id = processing()

        val race = race(first = { settlement().complete(id, TX_HASH) }, rival = { settlement().fail(id, TX_HASH) })

        assertThat(race.first.getOrNull()).isEqualTo(true)
        assertThat(race.rival.getOrNull()).`as`("the late failure (or ${race.rival.exceptionOrNull()})").isEqualTo(false)

        assertBalance(available = FUNDED - AMOUNT, pending = BigDecimal.ZERO)
        assertThat(payouts()).`as`("CRYPTO_WITHDRAWAL ledger rows").isEqualTo(1)
        assertThat(row(id)["status"]).isEqualTo("COMPLETED")
        verifyNoInteractions(pauses)
    }

    @Test
    fun `a completion is stamped with its time`() {
        val id = processing()
        val before = System.currentTimeMillis()

        assertThat(settlement().complete(id, TX_HASH)).isTrue()

        assertThat((row(id)["completed_at"] as java.sql.Timestamp).time).isBetween(before - 1_000, System.currentTimeMillis() + 1_000)
        assertThat(row(id)["approved_at"]).`as`("a completion is not an approval").isNull()
    }

    @Test
    fun `a dead transaction past max-resends goes back to the queue, starts the review clock and counts the death`() {
        val id = processing(resendCount = 3)
        val before = System.currentTimeMillis()

        assertThat(settlement().resend(id, TX_HASH)).isTrue()

        val after = System.currentTimeMillis() + 1_000

        assertThat((row(id)["queued_at"] as java.sql.Timestamp).time).`as`("re-queued now").isBetween(before - 1_000, after)
        assertThat((row(id)["review_started_at"] as java.sql.Timestamp).time).`as`("review began now").isBetween(before - 1_000, after)
        // The cancel rule reads this: with max-resends 0 it stayed 0 for ever.
        assertThat(row(id)).containsEntry("resend_count", 4)
    }

    @Test
    fun `a dead transaction that goes straight to an admin counts the death even when max-resends is 0`() {
        val id = processing()

        assertThat(settlement(maxResends = 0).resend(id, TX_HASH)).isTrue()

        assertThat(row(id)).containsEntry("status", "REQUESTED").containsEntry("resend_count", 1)
    }

    @Test
    fun `a dead transaction resent keeps the approval time it had`() {
        val approved = Date(1_700_000_000_000)
        val id = processing(approvedAt = approved)

        assertThat(settlement().resend(id, TX_HASH)).isTrue()

        assertThat((row(id)["approved_at"] as java.sql.Timestamp).time).isEqualTo(approved.time)
    }

    @Test
    fun `a dead transaction whose own transaction rolls back counts nothing and logs nothing`() {
        // A count taken before the commit counts something that never
        // happened, and the next poll counts it again.
        val id = processing()

        TransactionTemplate(transactionManager).execute { status ->
            assertThat(settlement().resend(id, TX_HASH)).isTrue()
            status.setRollbackOnly()
        }

        assertThat(row(id)).containsEntry("status", "PROCESSING")
        assertThat(registry.counter(DEAD, "outcome", "resent").count()).isZero()
        assertThat(registry.counter(DEAD, "outcome", "held").count()).isZero()
        assertThat(warnings()).isEmpty()
    }

    @Test
    fun `a dead transaction past max-resends starts the review clock afresh, not at an earlier review's time`() {
        val id = processing(resendCount = 3, reviewStartedAt = Date(1_700_000_000_000))
        val before = System.currentTimeMillis()

        assertThat(settlement().resend(id, TX_HASH)).isTrue()

        assertThat((row(id)["review_started_at"] as java.sql.Timestamp).time).isBetween(before - 1_000, System.currentTimeMillis() + 1_000)
    }

    @Test
    fun `the resend line names the dead transaction, its nonce and which attempt this is`() {
        val id = processing(resendCount = 0)

        assertThat(settlement().resend(id, TX_HASH)).isTrue()

        assertThat(warnings()).containsExactly(
            "Withdrawal $id: tx $TX_HASH at nonce 4 can never be mined, another transaction took its nonce. " +
                "Sending it again on a new one (1 of 3)",
        )
    }

    @Test
    fun `the held line names the dead transaction, its nonce and how many times it was sent`() {
        val id = processing(resendCount = 3)

        assertThat(settlement().resend(id, TX_HASH)).isTrue()

        assertThat(warnings()).containsExactly(
            "Withdrawal $id: tx $TX_HASH at nonce 7 can never be mined, another transaction took its nonce. " +
                "Sent 4 times already: back to the admin queue",
        )
        assertThat(row(id)["hold_reason"] as String).contains("same nonce 4 times")
    }

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    @Test
    fun `a failed auto-filed payout gives the money back, fails the row and pauses the instruction in one go`() {
        val auto =
            instructions.saveAndFlush(
                CryptoAutoWithdrawal(
                    user = user,
                    enabled = true,
                    thresholdUsd = BigDecimal("50.00"),
                    network = CryptoNetwork.ETH,
                    token = CryptoToken.USDT,
                    toAddress = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F",
                ),
            )
        val id = processing(filedByAutoWithdrawal = true)
        val published = mock(ApplicationEventPublisher::class.java)
        val realPause = AutoWithdrawalPauseService(instructions, published)

        assertThat(settlement(pauses = realPause).fail(id, TX_HASH)).isTrue()

        assertBalance(available = FUNDED, pending = BigDecimal.ZERO)
        assertThat(row(id)).containsEntry("status", "FAILED")
        assertThat(instructions.findById(auto.id!!).get().enabled).`as`("the instruction").isFalse()
        verify(published).publishEvent(nn(any(AutoWithdrawalPausedEvent::class.java)))
    }

    @Test
    fun `a dead transaction sends the withdrawal again on a new nonce, and nothing moves on the ledger`() {
        // EG-514: another transaction took its nonce, so its own can never be
        // mined. Nothing left the hot wallet for it: the hold stays, and the
        // next tick sends it again.
        val id = processing()

        assertThat(settlement().resend(id, TX_HASH)).isTrue()

        assertBalance(available = FUNDED - AMOUNT, pending = AMOUNT)
        assertThat(payouts()).`as`("CRYPTO_WITHDRAWAL ledger rows").isZero()
        assertThat(row(id)).containsEntry("status", "APPROVED").containsEntry("resend_count", 1)
        assertThat(row(id).filterKeys { it in TX_COLUMNS }.values).`as`("its transaction").containsOnlyNulls()
        assertThat(registry.counter(DEAD, "outcome", "resent").count()).isEqualTo(1.0)
        verifyNoInteractions(pauses)
    }

    @Test
    fun `after max-resends a dead transaction sends the withdrawal back to an admin instead`() {
        val id = processing(resendCount = 3, autoApproveAfter = Date(0))

        assertThat(settlement().resend(id, TX_HASH)).isTrue()

        // REQUESTED with a hold reason and no clock: it waits for a human,
        // and the expired-hold sweep cannot approve it by itself.
        assertBalance(available = FUNDED - AMOUNT, pending = AMOUNT)
        assertThat(row(id))
            .containsEntry("status", "REQUESTED")
            .containsEntry(
                "hold_reason",
                "Its transaction was knocked out by another one on the same nonce 4 times. " +
                    "Check the hot wallet's transactions before approving it again.",
            ).containsEntry("auto_approve_after", null)
            .containsEntry("resend_count", 4)
        assertThat(row(id).filterKeys { it in TX_COLUMNS }.values).`as`("its transaction").containsOnlyNulls()
        assertThat(registry.counter(DEAD, "outcome", "held").count()).isEqualTo(1.0)
        verifyNoInteractions(pauses)
    }

    /** The settlement as Spring wires it, over [withdrawals] and the real money. */
    private fun settlement(
        withdrawals: CryptoWithdrawalRepository = this.withdrawals,
        pauses: AutoWithdrawalPauseService = this.pauses,
        maxResends: Int = CryptoProperties.Withdrawal().maxResends,
    ): CryptoWithdrawalSettlement =
        transactional(
            CryptoWithdrawalSettlement(
                cryptoWithdrawalRepository = withdrawals,
                moneyService = money,
                autoWithdrawalPauseService = pauses,
                cryptoProperties = CryptoProperties(withdrawal = CryptoProperties.Withdrawal(maxResends = maxResends)),
                meterRegistry = registry,
            ),
            transactionManager,
        )

    /** The real repository, except that saving a withdrawal fails: the database went away between the money and the status. */
    private fun unsaveable(): CryptoWithdrawalRepository =
        object : CryptoWithdrawalRepository by withdrawals {
            override fun <S : CryptoWithdrawal> save(entity: S): S = throw IllegalStateException(SAVE_REFUSED)
        }

    /** A withdrawal of [AMOUNT] on the chain as [txHash], its money reserved in the same transaction, as a filing does. */
    private fun processing(
        txHash: String = TX_HASH,
        resendCount: Int = 0,
        autoApproveAfter: Date? = null,
        approvedAt: Date? = null,
        filedByAutoWithdrawal: Boolean = false,
        reviewStartedAt: Date? = null,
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
                        status = CryptoWithdrawalStatus.PROCESSING,
                        txHash = txHash,
                        nonce = 4L + resendCount,
                        rawTx = "0xsigned",
                        submittedAt = Date(),
                        resendCount = resendCount,
                        autoApproveAfter = autoApproveAfter,
                        approvedAt = approvedAt,
                        reviewStartedAt = reviewStartedAt,
                        filedByAutoWithdrawal = filedByAutoWithdrawal,
                    ),
                ).id!!
        }

    private fun row(withdrawal: Long): Map<String, Any?> =
        JdbcTemplate(dataSource).queryForMap(
            """
            select status, failure_reason, hold_reason, auto_approve_after, resend_count, tx_hash, nonce, raw_tx, submitted_at,
                   approved_at, completed_at, queued_at, review_started_at
              from crypto_withdrawals
             where id = ?
            """,
            withdrawal,
        )

    private fun assertBalance(
        available: BigDecimal,
        pending: BigDecimal,
    ) {
        val balance = balances.findByUserIdAndCurrency(user.id!!, "USD")!!

        assertThat(balance.availableAmount).`as`("available").isEqualByComparingTo(available)
        assertThat(balance.pendingAmount).`as`("pending").isEqualByComparingTo(pending)
    }

    /** The ledger rows that say money left the platform for a withdrawal. */
    private fun payouts(): Int = ledger.findAllByUserIdOrderByCreatedAtDesc(user.id!!).count { it.type == BalanceTxType.CRYPTO_WITHDRAWAL }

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
        const val TX_HASH = "0x5d0b3ae1e3c1bd8c0c4b0b0f1b4f6e7a2c9d8e7f6a5b4c3d2e1f0a9b8c7d6e5f"
        const val NEW_TX_HASH = "0x9a8b7c6d5e4f3a2b1c0d9e8f7a6b5c4d3e2f1a0b9c8d7e6f5a4b3c2d1e0f9a8b"
        const val SAVE_REFUSED = "the database went away before the status was saved"
        const val DEAD = "pc2e.crypto.withdrawals.dead"
        val TX_COLUMNS = setOf("tx_hash", "nonce", "raw_tx", "submitted_at")
        val FUNDED = BigDecimal("200.00")
        val AMOUNT = BigDecimal("100.00")
        val FEE = BigDecimal("1.00")
    }
}
