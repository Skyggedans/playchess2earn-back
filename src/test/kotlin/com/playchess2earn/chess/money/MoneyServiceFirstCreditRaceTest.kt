package com.playchess2earn.chess.money

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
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
 * Two first credits to the same player at once (EG-616): two brands' mission
 * rewards reaching somebody who has never had a balance, each in its own
 * transaction.
 *
 * Both find no row, and both have to open one. Only one row may come of it,
 * and both rewards must land on it: the second transaction cannot be refused
 * for the first one's insert, because each brand has already been charged by
 * then and a rolled-back claim is a reward the player was shown and did not
 * get.
 *
 * Against Postgres, with each side in a transaction of its own and pinned as
 * the other race tests are: the first side opens the row and holds its
 * transaction until the other is parked behind a lock or done.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MoneyServiceFirstCreditRaceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val executor = Executors.newFixedThreadPool(2)

    private lateinit var money: MoneyService
    private lateinit var firstBrand: User
    private lateinit var secondBrand: User
    private lateinit var newcomer: User

    @BeforeEach
    fun setUp() {
        money = MoneyService(balances, ledger, MoneyProperties(enforce = true))

        firstBrand = funded("brand1", FIRST_CAMPAIGN)
        secondBrand = funded("brand2", SECOND_CAMPAIGN)
        newcomer = player("new")
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        val jdbc = JdbcTemplate(dataSource)

        listOf(firstBrand, secondBrand, newcomer).forEach {
            listOf("balance_transactions", "user_balances").forEach { table -> jdbc.update("delete from $table where user_id = ?", it.id) }
        }

        users.deleteAll(listOf(firstBrand, secondBrand, newcomer))
    }

    @Test
    fun `two first rewards at once open one balance and both land on it`() {
        val race =
            race(
                first = { pay(firstBrand, FIRST_CAMPAIGN, BigDecimal("2.00")) },
                rival = { pay(secondBrand, SECOND_CAMPAIGN, BigDecimal("3.00")) },
            )

        assertThat(race.first.getOrThrow()).isEqualTo(true)
        assertThat(race.rival.getOrThrow()).isEqualTo(true)

        val jdbc = JdbcTemplate(dataSource)

        assertThat(jdbc.queryForObject("select count(*) from user_balances where user_id = ?", Int::class.java, newcomer.id))
            .describedAs("the newcomer's balance rows")
            .isEqualTo(1)
        assertThat(jdbc.queryForObject("select available_amount from user_balances where user_id = ?", BigDecimal::class.java, newcomer.id))
            .isEqualByComparingTo("5.00")
        assertThat(
            jdbc
                .queryForList(
                    "select amount from balance_transactions where user_id = ? and type = 'MISSION_REWARD'",
                    BigDecimal::class.java,
                    newcomer.id,
                ).map { it.setScale(2).toPlainString() },
        ).containsExactlyInAnyOrder("2.00", "3.00")
    }

    private fun pay(
        brand: User,
        campaign: String,
        amount: BigDecimal,
    ): Boolean =
        money.payFromReserve(
            holderUserId = brand.id!!,
            referenceType = MoneyService.REF_SPONSORSHIP,
            referenceId = campaign,
            toUser = newcomer,
            amount = amount,
            debitType = BalanceTxType.SPONSORSHIP_SPEND,
            creditType = BalanceTxType.MISSION_REWARD,
        )

    private fun funded(
        name: String,
        campaign: String,
    ): User {
        val brand = player(name)

        inTransaction {
            money.credit(brand, BigDecimal("100.00"), BalanceTxType.FIAT_DEPOSIT, null, null)
            money.reserve(brand, MoneyService.REF_SPONSORSHIP, campaign, BigDecimal("50.00"))
        }

        return brand
    }

    private fun player(name: String): User =
        users.save(User(email = "eg616r-$name@example.com", nickname = "eg616r$name", roles = listOf(UserRole.USER)))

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
        const val FIRST_CAMPAIGN = "eg616-race-1"
        const val SECOND_CAMPAIGN = "eg616-race-2"
    }
}
