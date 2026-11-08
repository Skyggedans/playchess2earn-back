package com.playchess2earn.chess.money

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import javax.sql.DataSource

/**
 * A hold of a fraction of a cent, and what its release hands back (EG-692).
 *
 * `user_balances` and `balance_transactions` keep cents (`NUMERIC(19, 2)`), and
 * Postgres rounds whatever it is given. A hold of 5.005 out of 100.00 stores
 * available 95.00 and pending 5.01. A withdrawal's cancel then returns the
 * 5.005 its own row kept, and a game escrow's cancel returns the 5.01 the
 * ledger kept: 100.01 either way, a cent nobody paid, on every cycle.
 *
 * Postgres, not a mocked repository, because the rounding is the database's:
 * each step commits in its own transaction, as a filing and a cancel do, and
 * the balance is read back from the table.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MoneyServiceSubCentTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private lateinit var money: MoneyService
    private lateinit var user: User

    @BeforeEach
    fun setUp() {
        money = MoneyService(balances, ledger, MoneyProperties(enforce = true))
        user = users.save(User(email = "eg692@example.com", nickname = "eg692", roles = listOf(UserRole.USER)))

        balances.saveAndFlush(UserBalance(user = user, availableAmount = FUNDED))
    }

    @AfterEach
    fun tearDown() {
        val jdbc = JdbcTemplate(dataSource)

        listOf("balance_transactions", "user_balances").forEach {
            jdbc.update("delete from $it where user_id = ?", user.id)
        }

        users.delete(user)
    }

    @Test
    fun `a withdrawal hold of a fraction of a cent is refused, so its cancel cannot hand back a cent nobody paid`() {
        val hold = runCatching { inTransaction { money.reserveForWithdrawal(user, SUB_CENT) } }

        if (hold.isSuccess) inTransaction { money.releaseWithdrawal(user, SUB_CENT) }

        assertBalance(available = FUNDED, pending = BigDecimal.ZERO)
        assertThat((hold.exceptionOrNull() as? ApiException)?.statusCode).`as`("refusal").isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `a game escrow of a fraction of a cent is refused, so its cancel cannot hand back a cent nobody paid`() {
        val hold = runCatching { inTransaction { money.reserve(user, LOBBY_GAME, SUB_CENT) } }

        if (hold.isSuccess) inTransaction { money.cancelReserve(LOBBY_GAME) }

        assertBalance(available = FUNDED, pending = BigDecimal.ZERO)
        assertThat((hold.exceptionOrNull() as? ApiException)?.statusCode).`as`("refusal").isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(
            JdbcTemplate(dataSource).queryForObject("select count(*) from balance_transactions where user_id = ?", Int::class.java, user.id),
        ).`as`("ledger rows").isZero()
    }

    @Test
    fun `whole cents written with trailing zeros are still whole cents`() {
        // 5.010 has scale 3 and is exactly 5.01: refusing it would refuse a
        // client that formats to three places, for no money at all.
        inTransaction { money.reserveForWithdrawal(user, BigDecimal("5.010")) }

        assertBalance(available = BigDecimal("94.99"), pending = BigDecimal("5.01"))
    }

    /** The balance as the table holds it, rounding included. */
    private fun assertBalance(
        available: BigDecimal,
        pending: BigDecimal,
    ) {
        val row =
            JdbcTemplate(dataSource).queryForMap(
                "select available_amount, pending_amount from user_balances where user_id = ?",
                user.id,
            )

        assertThat(row["available_amount"] as BigDecimal).`as`("available").isEqualByComparingTo(available)
        assertThat(row["pending_amount"] as BigDecimal).`as`("pending").isEqualByComparingTo(pending)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private companion object {
        const val LOBBY_GAME = "eg692-lobby"
        val FUNDED = BigDecimal("100.00")
        val SUB_CENT = BigDecimal("5.005")
    }
}
