package com.playchess2earn.chess.money

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeast
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal

/**
 * Giving back part of one user's escrow (EG-613): the branches of
 * [MoneyService.releasePartOfReserve] itself.
 */
class MoneyServiceReleasePartTest {
    private val userBalanceRepository = mock(UserBalanceRepository::class.java)
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)

    private val alice = User(id = 1L, email = "a@example.com", nickname = "a", roles = listOf(UserRole.USER))

    private fun service(isEnforced: Boolean = true) =
        MoneyService(userBalanceRepository, balanceTransactionRepository, MoneyProperties(enforce = isEnforced))

    @Test
    fun `with enforcement off nothing is written`() {
        holds("10")
        balance()

        service(isEnforced = false).releasePartOfReserve(1L, MoneyService.REF_TOURNAMENT, "t-1", BigDecimal("10"))

        verify(balanceTransactionRepository, never()).save(nn(ArgumentMatchers.any(BalanceTransaction::class.java)))
    }

    @Test
    fun `an amount above the hold is capped at what is held`() {
        holds("10")
        balance()

        service().releasePartOfReserve(1L, MoneyService.REF_TOURNAMENT, "t-1", BigDecimal("50"))

        assertThat(released()).isEqualByComparingTo("10")
    }

    @Test
    fun `less than the hold leaves the rest held`() {
        holds("10", "250")
        balance()

        service().releasePartOfReserve(1L, MoneyService.REF_TOURNAMENT, "t-1", BigDecimal("10"))

        assertThat(released()).isEqualByComparingTo("10")
    }

    @Test
    fun `a user with no hold gets no row`() {
        holds()
        balance()

        service().releasePartOfReserve(1L, MoneyService.REF_TOURNAMENT, "t-1", BigDecimal("10"))

        verify(balanceTransactionRepository, never()).save(nn(ArgumentMatchers.any(BalanceTransaction::class.java)))
    }

    private fun holds(vararg amounts: String) {
        given(balanceTransactionRepository.findAllByReferenceTypeAndReferenceId(MoneyService.REF_TOURNAMENT, "t-1"))
            .willReturn(
                amounts.map {
                    BalanceTransaction(
                        user = alice,
                        type = BalanceTxType.GAME_RESERVE,
                        amount = BigDecimal(it).negate(),
                        balanceAfter = BigDecimal.ZERO,
                        referenceType = MoneyService.REF_TOURNAMENT,
                        referenceId = "t-1",
                    )
                },
            )
    }

    private fun balance() {
        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD"))
            .willReturn(UserBalance(id = 1L, user = alice, availableAmount = BigDecimal("1000")))
        given(userBalanceRepository.saveAndFlush(nn(ArgumentMatchers.any(UserBalance::class.java))))
            .willAnswer { it.arguments[0] }
    }

    private fun released(): BigDecimal {
        val rows = ArgumentCaptor.forClass(BalanceTransaction::class.java)

        verify(balanceTransactionRepository, atLeast(0)).save(nn(rows.capture()))

        return rows.allValues
            .filter { it.type == BalanceTxType.GAME_RESERVE_RELEASE }
            .fold(BigDecimal.ZERO) { acc, row -> acc.add(row.amount) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
