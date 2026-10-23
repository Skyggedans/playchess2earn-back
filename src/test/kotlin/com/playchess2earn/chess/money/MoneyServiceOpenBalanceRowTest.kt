package com.playchess2earn.chess.money

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.slf4j.LoggerFactory
import java.math.BigDecimal

/**
 * How a balance row comes into being for somebody who has never had one, and
 * what the two withdrawal finalisers do when there is none (EG-622).
 *
 * The row is opened by [UserBalanceRepository.insertIfAbsent] — a native
 * `on conflict do nothing` — and then read back. Never by a JPA insert whose
 * unique violation is caught: Postgres marks the transaction rollback-only on
 * that violation, so the catch's re-read fails with it and the whole write is
 * lost. For a player's first two writes at once, one of them is money that was
 * already taken off somebody else and would never arrive. The race itself is
 * pinned against Postgres in `MoneyServiceFirstCreditRaceTest`; these pin the
 * shape of the call, which a mock can see and the database cannot.
 */
class MoneyServiceOpenBalanceRowTest {
    private val balances = mock(UserBalanceRepository::class.java)
    private val ledger = mock(BalanceTransactionRepository::class.java)

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(MoneyService::class.java) as Logger

    private val money = MoneyService(balances, ledger, MoneyProperties(enforce = true))

    private val newcomer = user(7L)

    @BeforeEach
    fun watchTheLog() {
        appender.start()
        logger.addAppender(appender)

        given(balances.saveAndFlush(nn(any(UserBalance::class.java)))).willAnswer { it.getArgument<UserBalance>(0) }
    }

    @AfterEach
    fun releaseTheLog() {
        logger.detachAppender(appender)
    }

    @Test
    fun `a first write opens the row with the conflict-safe insert and lands on it`() {
        given(balances.findByUserIdAndCurrency(7L, USD)).willReturn(null).willReturn(row())

        money.credit(newcomer, BigDecimal("7.00"), BalanceTxType.FIAT_DEPOSIT, null, null)

        verify(balances).insertIfAbsent(7L, USD)

        val saved = ArgumentCaptor.forClass(UserBalance::class.java)

        verify(balances).saveAndFlush(nn(saved.capture()))

        assertThat(saved.value.availableAmount).isEqualByComparingTo("7.00")
        assertThat(saved.value.id).describedAs("the row the insert left behind, not a second one").isEqualTo(ROW_ID)
    }

    @Test
    fun `a first write never inserts the row through JPA, whose violation would abort the transaction`() {
        given(balances.findByUserIdAndCurrency(7L, USD)).willReturn(null).willReturn(row())

        money.credit(newcomer, BigDecimal("7.00"), BalanceTxType.FIAT_DEPOSIT, null, null)

        val saved = ArgumentCaptor.forClass(UserBalance::class.java)

        verify(balances).saveAndFlush(nn(saved.capture()))

        // A JPA insert is a save of an entity with no id. Only updates to the
        // row the native insert opened may go through the repository.
        assertThat(saved.allValues.map { it.id }).doesNotContainNull()
    }

    @Test
    fun `a write that finds no row even after opening one fails rather than guessing`() {
        given(balances.findByUserIdAndCurrency(7L, USD)).willReturn(null)

        assertThatThrownBy { money.credit(newcomer, BigDecimal("7.00"), BalanceTxType.FIAT_DEPOSIT, null, null) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("7")

        verify(balances, never()).saveAndFlush(nn(any(UserBalance::class.java)))
        verify(ledger, never()).save(nn(any(BalanceTransaction::class.java)))
    }

    @Test
    fun `settling a withdrawal against no balance row writes nothing and says so`() {
        given(balances.findByUserIdAndCurrency(7L, USD)).willReturn(null)

        money.settleWithdrawal(newcomer, BigDecimal("10.00"), "42")

        verify(balances, never()).saveAndFlush(nn(any(UserBalance::class.java)))
        verify(ledger, never()).save(nn(any(BalanceTransaction::class.java)))

        assertThat(warning()).contains("7", "10.00", "42")
    }

    @Test
    fun `releasing a withdrawal hold against no balance row returns nothing and says so`() {
        given(balances.findByUserIdAndCurrency(7L, USD)).willReturn(null)

        money.releaseWithdrawal(newcomer, BigDecimal("10.00"))

        verify(balances, never()).saveAndFlush(nn(any(UserBalance::class.java)))

        assertThat(warning()).contains("7", "10.00")
    }

    private fun warning(): String {
        val warnings = appender.list.filter { it.level == Level.WARN }

        assertThat(warnings).describedAs("a WARN about the write that found no balance").hasSize(1)

        return warnings.single().formattedMessage
    }

    private fun row() = UserBalance(id = ROW_ID, user = newcomer)

    private fun user(id: Long) = User(id = id, email = "eg622-$id@example.com", nickname = "eg622u$id", roles = listOf(UserRole.USER))

    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val USD = "USD"
        const val ROW_ID = 100L
    }
}
