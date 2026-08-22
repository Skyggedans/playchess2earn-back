package com.playchess2earn.chess.money

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal

/**
 * The forgiving debit.
 *
 * Every other downward movement in the ledger works against escrow this service
 * put there itself, so it knows the money is present. A fair-play clawback
 * reverses a settlement from weeks ago, by which time the funds may have been
 * staked, lost or withdrawn — so it takes what it finds and the platform covers
 * the rest. Getting that wrong would turn one player's sanction into a debt.
 */
class MoneyServiceDebitTest {
    private val userBalanceRepository = mock(UserBalanceRepository::class.java)
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user() = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun service(available: String): MoneyService {
        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(
            UserBalance(id = 100L, user = user(), availableAmount = BigDecimal(available), pendingAmount = BigDecimal("7")),
        )
        given(userBalanceRepository.saveAndFlush(nn(any(UserBalance::class.java))))
            .willAnswer { inv -> inv.getArgument<UserBalance>(0) }

        return MoneyService(userBalanceRepository, balanceTransactionRepository, MoneyProperties(enforce = true))
    }

    private fun debit(service: MoneyService, amount: String): BigDecimal =
        service.debitUpTo(
            user = user(),
            amount = BigDecimal(amount),
            type = BalanceTxType.FAIRPLAY_CLAWBACK,
            referenceType = MoneyService.REF_TRIBUNAL_CASE,
            referenceId = "1531",
        )

    @Test
    fun `it takes the whole amount when the balance covers it`() {
        val service = service(available = "50.00")

        assertThat(debit(service, "10.50")).isEqualByComparingTo("10.50")

        val saved = ArgumentCaptor.forClass(UserBalance::class.java)

        verify(userBalanceRepository).saveAndFlush(nn(saved.capture()))
        assertThat(saved.value.availableAmount).isEqualByComparingTo("39.50")
    }

    @Test
    fun `it takes only what is there and never goes negative`() {
        val service = service(available = "4.00")

        assertThat(debit(service, "10.50")).isEqualByComparingTo("4.00")

        val saved = ArgumentCaptor.forClass(UserBalance::class.java)

        verify(userBalanceRepository).saveAndFlush(nn(saved.capture()))
        assertThat(saved.value.availableAmount).isEqualByComparingTo("0.00")
    }

    @Test
    fun `on an empty balance it takes nothing and writes no row`() {
        val service = service(available = "0.00")

        assertThat(debit(service, "10.50")).isEqualByComparingTo("0")

        // A zero-amount movement is not a movement.
        verify(userBalanceRepository, never()).saveAndFlush(nn(any(UserBalance::class.java)))
        verify(balanceTransactionRepository, never()).save(nn(any(BalanceTransaction::class.java)))
    }

    /** Pending is escrow and in-flight withdrawals — not the platform's to claw back. */
    @Test
    fun `it never touches pending`() {
        val service = service(available = "50.00")

        debit(service, "10.50")

        val saved = ArgumentCaptor.forClass(UserBalance::class.java)

        verify(userBalanceRepository).saveAndFlush(nn(saved.capture()))
        assertThat(saved.value.pendingAmount).isEqualByComparingTo("7")
    }

    @Test
    fun `it records a signed negative row with the running balance`() {
        val service = service(available = "50.00")

        debit(service, "10.50")

        val row = ArgumentCaptor.forClass(BalanceTransaction::class.java)

        verify(balanceTransactionRepository).save(nn(row.capture()))
        assertThat(row.value.type).isEqualTo(BalanceTxType.FAIRPLAY_CLAWBACK)
        assertThat(row.value.amount).isEqualByComparingTo("-10.50")
        assertThat(row.value.balanceAfter).isEqualByComparingTo("39.50")
        // Not REF_LOBBY_GAME: heldByUser replays those rows to work out
        // outstanding escrow, and a fair-play movement filed there would corrupt it.
        assertThat(row.value.referenceType).isEqualTo(MoneyService.REF_TRIBUNAL_CASE)
        assertThat(row.value.referenceId).isEqualTo("1531")
    }

    @Test
    fun `a non-positive amount is a no-op`() {
        val service = service(available = "50.00")

        assertThat(debit(service, "0")).isEqualByComparingTo("0")

        verify(balanceTransactionRepository, never()).save(nn(any(BalanceTransaction::class.java)))
    }
}
