package com.playchess2earn.chess.money

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * The strict debit a purchase is paid with (EG-807): exactly the price off
 * available, or nothing at all.
 *
 * Unlike [MoneyService.debitUpTo], which takes what it can, a sale that
 * cannot be paid in full must not take a cent — the caller refuses it
 * instead. And it is the player's own money, so it moves whatever the stake
 * switch says.
 */
class MoneyServiceChargeTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var transactions: BalanceTransactionRepository

    private lateinit var buyer: User

    @BeforeEach
    fun setUp() {
        buyer = users.save(User(email = "eg807-buyer@example.com", nickname = "eg807buyer", roles = listOf(UserRole.USER)))
    }

    private fun money(enforce: Boolean = false) = MoneyService(balances, transactions, MoneyProperties(enforce = enforce))

    private fun available(): BigDecimal = balances.findByUserIdAndCurrency(buyer.id!!, "USD")!!.availableAmount

    private fun charge(
        amount: String,
        enforce: Boolean = false,
    ): Boolean = money(enforce).charge(buyer, BigDecimal(amount), BalanceTxType.AI_ANALYSIS_PURCHASE, "AnalysisCreditPurchase", "key-1")

    @Test
    fun `a charge the balance covers takes exactly the price and writes one row`() {
        balances.save(UserBalance(user = buyer, availableAmount = BigDecimal("5.00")))

        assertThat(charge("4.00")).isTrue()
        assertThat(available()).isEqualByComparingTo("1.00")

        val row = transactions.findAllByUserIdOrderByCreatedAtDesc(buyer.id!!).single()

        assertThat(row.type).isEqualTo(BalanceTxType.AI_ANALYSIS_PURCHASE)
        assertThat(row.amount).isEqualByComparingTo("-4.00")
        assertThat(row.balanceAfter).isEqualByComparingTo("1.00")
        assertThat(row.referenceType).isEqualTo("AnalysisCreditPurchase")
        assertThat(row.referenceId).isEqualTo("key-1")
    }

    @Test
    fun `a charge the balance cannot cover takes nothing at all`() {
        balances.save(UserBalance(user = buyer, availableAmount = BigDecimal("3.99")))

        assertThat(charge("4.00")).isFalse()
        assertThat(available()).isEqualByComparingTo("3.99")
        assertThat(transactions.findAllByUserIdOrderByCreatedAtDesc(buyer.id!!)).isEmpty()
    }

    @Test
    fun `a charge to somebody with no balance row takes nothing and opens none`() {
        assertThat(charge("1.00")).isFalse()
        assertThat(balances.findByUserIdAndCurrency(buyer.id!!, "USD")).isNull()
    }

    @Test
    fun `pending money is never spent by a charge`() {
        balances.save(UserBalance(user = buyer, availableAmount = BigDecimal("1.00"), pendingAmount = BigDecimal("10.00")))

        assertThat(charge("4.00")).isFalse()
    }

    @Test
    fun `a charge moves the money with the stake switch off as well as on`() {
        balances.save(UserBalance(user = buyer, availableAmount = BigDecimal("2.00")))

        assertThat(charge("1.00", enforce = false)).isTrue()
        assertThat(charge("1.00", enforce = true)).isTrue()
        assertThat(available()).isEqualByComparingTo("0.00")
    }

    @Test
    fun `a fraction of a cent, zero or a negative amount is refused`() {
        balances.save(UserBalance(user = buyer, availableAmount = BigDecimal("5.00")))

        listOf("1.005", "0", "-1.00").forEach { amount ->
            assertThatThrownBy { charge(amount) }.isInstanceOf(ApiException::class.java)
        }

        assertThat(available()).isEqualByComparingTo("5.00")
    }
}
