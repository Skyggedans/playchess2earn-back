package com.playchess2earn.chess.money

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal


/**
 * Exercises the full reserve → settle flow against an in-memory fake ledger, so
 * the multi-step release-then-charge sequence runs on evolving state (static
 * stubs cannot model the intermediate reloads).
 */
class MoneyServiceSettleTest {

    private val userBalanceRepository = mock(UserBalanceRepository::class.java)
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)

    private val balances = mutableMapOf<Long, UserBalance>()
    private val txRows = mutableListOf<BalanceTransaction>()

    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long) =
        User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun seed(user: User, available: String) {
        balances[user.id!!] = UserBalance(id = user.id, user = user, availableAmount = BigDecimal(available))
    }

    private fun service(): MoneyService {
        given(userBalanceRepository.findByUserIdAndCurrency(anyLong(), nn(eq("USD"))))
            .willAnswer { inv -> balances[inv.getArgument<Long>(0)] }
        given(userBalanceRepository.saveAndFlush(nn(any(UserBalance::class.java))))
            .willAnswer { inv -> inv.getArgument<UserBalance>(0).also { balances[it.user.id!!] = it } }
        given(balanceTransactionRepository.save(nn(any(BalanceTransaction::class.java))))
            .willAnswer { inv -> inv.getArgument<BalanceTransaction>(0).also { txRows.add(it) } }
        given(balanceTransactionRepository.findAllByReferenceTypeAndReferenceId(nn(anyString()), nn(anyString())))
            .willAnswer { inv ->
                val type = inv.getArgument<String>(0)
                val id = inv.getArgument<String>(1)
                txRows.filter { it.referenceType == type && it.referenceId == id }
            }

        return MoneyService(userBalanceRepository, balanceTransactionRepository, MoneyProperties(enforce = true))
    }

    private fun typesFor(userId: Long) = txRows.filter { it.user.id == userId }.map { it.type }

    private fun available(userId: Long) = balances.getValue(userId).availableAmount

    private fun pending(userId: Long) = balances.getValue(userId).pendingAmount

    @Test
    fun `decisive game pays the pot to the winner minus rake and consumes the loser's stake`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))

        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        // rake = 10 * 0.05 = 0.50 -> winner nets +9.50, loser -10, both escrow cleared.
        assertThat(available(1L)).isEqualByComparingTo("109.50")
        assertThat(available(2L)).isEqualByComparingTo("90")
        assertThat(pending(1L)).isEqualByComparingTo("0")
        assertThat(pending(2L)).isEqualByComparingTo("0")
        assertThat(typesFor(1L)).containsExactly(
            BalanceTxType.GAME_RESERVE, BalanceTxType.GAME_RESERVE_RELEASE, BalanceTxType.GAME_WIN,
        )
        assertThat(typesFor(2L)).containsExactly(
            BalanceTxType.GAME_RESERVE, BalanceTxType.GAME_RESERVE_RELEASE, BalanceTxType.GAME_LOSS,
        )
    }

    @Test
    fun `a draw refunds both stakes`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))

        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = null)

        assertThat(available(1L)).isEqualByComparingTo("100")
        assertThat(available(2L)).isEqualByComparingTo("100")
        assertThat(pending(1L)).isEqualByComparingTo("0")
        assertThat(pending(2L)).isEqualByComparingTo("0")
    }

    @Test
    fun `priority commission beyond the stake is taken as a house fee`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10")) // stake
        service.reserve(white, "lobby-1", BigDecimal("5"))  // priority commission
        service.reserve(black, "lobby-1", BigDecimal("10"))

        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        // white: -5 commission, +9.50 win over a refunded stake -> 100 + 4.50
        assertThat(available(1L)).isEqualByComparingTo("104.50")
        assertThat(available(2L)).isEqualByComparingTo("90")
        assertThat(typesFor(1L)).contains(BalanceTxType.COMMISSION, BalanceTxType.GAME_WIN)
    }

    @Test
    fun `settling twice does not double-pay`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))

        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)
        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        assertThat(available(1L)).isEqualByComparingTo("109.50")
        assertThat(available(2L)).isEqualByComparingTo("90")
    }
}
