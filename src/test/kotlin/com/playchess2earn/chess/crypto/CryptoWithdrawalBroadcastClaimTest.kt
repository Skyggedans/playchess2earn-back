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
import org.assertj.core.api.Assertions.assertThatThrownBy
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
 * The payout sender's claim on an approved withdrawal, against Postgres
 * (EG-581).
 *
 * The processor lists the approved withdrawals once per tick and sends each
 * one later. The sender used to save the copy it was handed as PROCESSING, so
 * an admin's reject that committed in between was written over: the money
 * handed back by the reject, and then sent as well. The claim is a conditional
 * update of the row as it is, so a withdrawal that stopped being approved is
 * never claimed, and a claimed one is no longer the admin's to reject.
 *
 * Out of any transaction, as the processor calls it: each claim commits on
 * its own, before anything is broadcast (EG-514). Each withdrawal is [AMOUNT]
 * out of a balance of [FUNDED], reserved as a filing reserves it.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CryptoWithdrawalBroadcastClaimTest : PostgresRepositoryTest() {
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
        user = users.save(User(email = "eg581-claim@example.com", nickname = "eg581claim", roles = listOf(UserRole.USER)))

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
    fun `a withdrawal rejected after the processor listed it is never claimed`() {
        val id = approved()
        val listed = withdrawals.findAllByStatusOrderByCreatedAtAscIdAsc(CryptoWithdrawalStatus.APPROVED).single { it.id == id }

        reject(id)

        val now = Date()

        assertThat(withdrawals.claimForBroadcast(listed.id!!, TX_HASH, NONCE, RAW_TX, now, now)).`as`("rows claimed").isZero()
        assertThat(row(id)).isEqualTo(mapOf("status" to "REJECTED", "tx_hash" to null, "nonce" to null, "raw_tx" to null))
        assertReleasedOnce()
    }

    @Test
    fun `a claim that waits on a reject still in flight claims nothing`() {
        // The reject has the row locked and its money handed back, not yet
        // committed, when the sender's claim arrives: the claim waits on the
        // row, and Postgres reads it again once the reject commits.
        val id = approved()

        val race =
            race(
                first = { reject(id) },
                rival = { Date().let { withdrawals.claimForBroadcast(id, TX_HASH, NONCE, RAW_TX, it, it) } },
            )

        assertThat(race.first.exceptionOrNull()).isNull()
        assertThat(race.rival.getOrNull()).`as`("rows claimed").isEqualTo(0)
        assertThat(row(id)["status"]).isEqualTo("REJECTED")
        assertReleasedOnce()
    }

    @Test
    fun `a claimed withdrawal can no longer be rejected`() {
        val id = approved()
        val now = Date()

        assertThat(withdrawals.claimForBroadcast(id, TX_HASH, NONCE, RAW_TX, now, now)).`as`("rows claimed").isEqualTo(1)

        val claimed = JdbcTemplate(dataSource).queryForMap("select * from crypto_withdrawals where id = ?", id)

        assertThat(claimed["status"]).isEqualTo("PROCESSING")
        assertThat(listOf(claimed["tx_hash"], claimed["nonce"], claimed["raw_tx"])).containsExactly(TX_HASH, NONCE, RAW_TX)
        assertThat((claimed["submitted_at"] as Date).time).`as`("submitted_at").isEqualTo(now.time)
        assertThat((claimed["updated_at"] as Date).time).`as`("updated_at").isEqualTo(now.time)

        // Claimed once: a second send of the same listing finds it taken.
        assertThat(withdrawals.claimForBroadcast(id, "0xanother", NONCE + 1, "0xother", now, now)).`as`("second claim").isZero()

        assertThatThrownBy { reject(id) }
            .isInstanceOfSatisfying(ApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
                assertThat(it.reason).isEqualTo("Withdrawal cannot be rejected")
            }

        assertThat(row(id)).isEqualTo(mapOf("status" to "PROCESSING", "tx_hash" to TX_HASH, "nonce" to NONCE, "raw_tx" to RAW_TX))

        val balance = balances.findByUserIdAndCurrency(user.id!!, "USD")!!

        assertThat(balance.availableAmount).`as`("available").isEqualByComparingTo(FUNDED.subtract(AMOUNT))
        assertThat(balance.pendingAmount).`as`("pending").isEqualByComparingTo(AMOUNT)
    }

    @Test
    fun `a TRX claim with no nonce and no raw transaction is recorded`() {
        // The TRX sender signs, claims, then broadcasts: it has a transaction
        // id but no nonce, and keeps no raw transaction to resend. Null binds
        // for both must still claim the row.
        val id = approved(network = CryptoNetwork.TRX)
        val now = Date()

        assertThat(withdrawals.claimForBroadcast(id, TRX_TX_ID, null, null, now, now)).`as`("rows claimed").isEqualTo(1)
        assertThat(row(id)).isEqualTo(mapOf("status" to "PROCESSING", "tx_hash" to TRX_TX_ID, "nonce" to null, "raw_tx" to null))
    }

    @Test
    fun `a refused send goes back to approved only from the claim that made it`() {
        val id = approved()
        val now = Date()

        assertThat(withdrawals.claimForBroadcast(id, TX_HASH, NONCE, RAW_TX, now, now)).isEqualTo(1)

        assertThat(withdrawals.releaseClaim(id, "0xanother", Date())).`as`("released by another claim").isZero()
        assertThat(row(id)["status"]).isEqualTo("PROCESSING")

        val later = Date(now.time + 1_000)

        assertThat(withdrawals.releaseClaim(id, TX_HASH, later)).`as`("released by its own claim").isEqualTo(1)

        val back = JdbcTemplate(dataSource).queryForMap("select * from crypto_withdrawals where id = ?", id)

        assertThat(back["status"]).isEqualTo("APPROVED")
        assertThat(listOf(back["tx_hash"], back["nonce"], back["raw_tx"], back["submitted_at"])).containsOnlyNulls()
        assertThat((back["updated_at"] as Date).time).`as`("updated_at").isEqualTo(later.time)

        // And it is the next tick's to claim again.
        assertThat(withdrawals.claimForBroadcast(id, "0xretried", NONCE, "0xresigned", later, later)).isEqualTo(1)
    }

    @Test
    fun `approved withdrawals are listed oldest first whatever their ids, and by id when filed at the same instant`() {
        // Ids come from per-replica blocks (EG-513): the later filing can
        // carry the lower id. Two filed at one instant still have one order,
        // the lower id first, as the lobby list's total order does (EG-374).
        val newer = approved(amount = SMALL)
        val tiedFirst = approved(amount = SMALL)
        val tiedSecond = approved(amount = SMALL)
        val older = approved(amount = SMALL)
        val jdbc = JdbcTemplate(dataSource)
        val now = System.currentTimeMillis()
        jdbc.update("update crypto_withdrawals set created_at = ? where id = ?", Date(now - 60_000), older)
        jdbc.update("update crypto_withdrawals set created_at = ? where id in (?, ?)", Date(now - 30_000), tiedSecond, tiedFirst)

        val listed =
            withdrawals
                .findAllByStatusOrderByCreatedAtAscIdAsc(CryptoWithdrawalStatus.APPROVED)
                .mapNotNull { it.id }
                .filter { it in setOf(older, tiedFirst, tiedSecond, newer) }

        assertThat(listed).containsExactly(older, tiedFirst, tiedSecond, newer)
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

    private fun reject(withdrawal: Long) = service().reject(withdrawal, REJECTER, "The address is not one this account has used")

    /** A withdrawal of [amount] on [network] approved for sending, its money reserved in the same transaction, as an auto-approved filing does. */
    private fun approved(
        amount: BigDecimal = AMOUNT,
        network: CryptoNetwork = CryptoNetwork.ETH,
    ): Long =
        inTransaction {
            money.reserveForWithdrawal(user, amount)

            withdrawals
                .save(
                    CryptoWithdrawal(
                        user = user,
                        network = network,
                        token = CryptoToken.USDT,
                        toAddress = "0x71C7656EC7ab88b098defB751B7401B5f6d8976F",
                        amount = amount,
                        amountUsd = amount,
                        feeUsd = FEE,
                        totalChargeUsd = amount,
                        netAmount = amount.subtract(FEE),
                        status = CryptoWithdrawalStatus.APPROVED,
                    ),
                ).id!!
        }

    private fun row(withdrawal: Long): Map<String, Any?> =
        JdbcTemplate(dataSource).queryForMap("select status, tx_hash, nonce, raw_tx from crypto_withdrawals where id = ?", withdrawal)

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
                    rival()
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
        const val REJECTER = 9002L
        const val TX_HASH = "0x5a1e"
        const val NONCE = 41L
        const val RAW_TX = "0xf86c2a"
        const val TRX_TX_ID = "7c2d9e0f3b"
        val FUNDED = BigDecimal("200.00")
        val AMOUNT = BigDecimal("100.00")
        val SMALL = BigDecimal("10.00")
        val FEE = BigDecimal("1.00")
    }
}
