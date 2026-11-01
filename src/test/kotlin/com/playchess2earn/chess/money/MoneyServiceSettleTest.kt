package com.playchess2earn.chess.money

import com.playchess2earn.chess.GameRule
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

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun seed(
        user: User,
        available: String,
    ) {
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
    @GameRule("GR-SCORE-03")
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
            BalanceTxType.GAME_RESERVE,
            BalanceTxType.GAME_RESERVE_RELEASE,
            BalanceTxType.GAME_WIN,
        )
        assertThat(typesFor(2L)).containsExactly(
            BalanceTxType.GAME_RESERVE,
            BalanceTxType.GAME_RESERVE_RELEASE,
            BalanceTxType.GAME_LOSS,
        )
    }

    @Test
    @GameRule("GR-SCORE-04")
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
        service.reserve(white, "lobby-1", BigDecimal("5")) // priority commission
        service.reserve(black, "lobby-1", BigDecimal("10"))

        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        // white: -5 commission, +9.50 win over a refunded stake -> 100 + 4.50
        assertThat(available(1L)).isEqualByComparingTo("104.50")
        assertThat(available(2L)).isEqualByComparingTo("90")
        assertThat(typesFor(1L)).contains(BalanceTxType.COMMISSION, BalanceTxType.GAME_WIN)
    }

    @Test
    fun `a free board's boost is taken whole as a house fee, with no wager and no rake, once`() {
        // EG-684: on a board with no stake the whole hold is the boost.
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("5"))

        val summary =
            service.settle("lobby-1", BigDecimal.ZERO, whiteUserId = 1L, blackUserId = 2L, winnerUserId = 2L)
        val again =
            service.settle("lobby-1", BigDecimal.ZERO, whiteUserId = 1L, blackUserId = 2L, winnerUserId = 2L)

        assertThat(available(1L)).isEqualByComparingTo("95")
        assertThat(pending(1L)).isEqualByComparingTo("0")
        assertThat(available(2L)).isEqualByComparingTo("100")
        assertThat(typesFor(1L)).containsExactly(
            BalanceTxType.GAME_RESERVE,
            BalanceTxType.GAME_RESERVE_RELEASE,
            BalanceTxType.COMMISSION,
        )
        assertThat(typesFor(2L)).isEmpty()
        assertThat(summary.rake).isEqualByComparingTo("0")
        assertThat(summary.settled).isTrue()
        assertThat(again.settled).isFalse()
        assertThat(again.heldNothing).isTrue()
    }

    @Test
    fun `reports what the result settled for`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))

        val summary =
            service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        assertThat(summary.stake).isEqualByComparingTo("10")
        assertThat(summary.rake).isEqualByComparingTo("0.50")
        assertThat(summary.winnerCredit).isEqualByComparingTo("9.50")
        assertThat(summary.settled).isTrue()
    }

    @Test
    fun `reports a draw as taking no rake`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))

        val summary =
            service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = null)

        assertThat(summary.rake).isEqualByComparingTo("0")
        assertThat(summary.settled).isTrue()
    }

    @Test
    fun `still reports the arithmetic when enforcement is off, but not as settled`() {
        val unenforced =
            MoneyService(userBalanceRepository, balanceTransactionRepository, MoneyProperties(enforce = false))

        val summary =
            unenforced.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        assertThat(summary.stake).isEqualByComparingTo("10")
        assertThat(summary.rake).isEqualByComparingTo("0.50")
        assertThat(summary.settled).isFalse()
        assertThat(txRows).isEmpty()
    }

    @Test
    fun `a re-settled game reports the same arithmetic without moving money twice`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))

        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)
        val second =
            service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        assertThat(second.rake).isEqualByComparingTo("0.50")
        assertThat(second.settled).isFalse()
    }

    @Test
    @GameRule("GR-SCORE-05")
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

    @Test
    fun `cancelling a game reserve hands both stakes back and says that it did`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))

        val released = service.cancelReserve("lobby-1")

        // Asserted on money rather than on calls: a test that mocks MoneyService
        // can only assert the ABSENCE of a refund, which is what let a cancelled
        // game keep both stakes locked in escrow for as long as it did.
        assertThat(released).isTrue()
        assertThat(available(1L)).isEqualByComparingTo("100")
        assertThat(available(2L)).isEqualByComparingTo("100")
        assertThat(pending(1L)).isEqualByComparingTo("0")
        assertThat(pending(2L)).isEqualByComparingTo("0")
    }

    @Test
    fun `cancelling twice reports the second run moved nothing`() {
        val white = user(1L)
        seed(white, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.cancelReserve("lobby-1")

        assertThat(service.cancelReserve("lobby-1")).isFalse()
        assertThat(available(1L)).isEqualByComparingTo("100")
    }

    @Test
    fun `cancelling reports nothing moved when enforcement is off`() {
        val unenforced = MoneyService(userBalanceRepository, balanceTransactionRepository, MoneyProperties(enforce = false))

        assertThat(unenforced.cancelReserve("lobby-1")).isFalse()
    }

    // --------------------------------------------- a staked series, round by round
    //
    // A staked rematch escrows both stakes again under the board's one key
    // (GameService, GR-SCORE-08). These pin what the ledger does with that:
    // it needed no change, and must not grow one by accident.

    @Test
    fun `each round of a series pays once, on the escrow its own rematch put up`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        // Round 1: escrowed at the join, white wins.
        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))
        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        // Round 2: the rematch escrows both again under the same key, black wins.
        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))
        val round2 = service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 2L)

        assertThat(round2.settled).isTrue()
        assertThat(available(1L)).isEqualByComparingTo("99.50")
        assertThat(available(2L)).isEqualByComparingTo("99.50")
        assertThat(pending(1L)).isEqualByComparingTo("0")
        assertThat(pending(2L)).isEqualByComparingTo("0")

        // A second settlement of round 2 finds nothing held and moves nothing.
        val again = service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 2L)

        assertThat(again.settled).isFalse()
        assertThat(available(2L)).isEqualByComparingTo("99.50")
    }

    @Test
    fun `aborting a later round refunds exactly that round's stakes`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))
        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)
        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))

        assertThat(service.cancelReserve("lobby-1")).isTrue()

        // Round 1's result stands; round 2's stakes are back where they were.
        assertThat(available(1L)).isEqualByComparingTo("109.50")
        assertThat(available(2L)).isEqualByComparingTo("90")
        assertThat(pending(1L)).isEqualByComparingTo("0")
        assertThat(pending(2L)).isEqualByComparingTo("0")
    }

    @Test
    fun `a priority bid is taken once, in the round it was placed for`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(white, "lobby-1", BigDecimal("5"))
        service.reserve(black, "lobby-1", BigDecimal("10"))
        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)
        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))
        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = null)

        assertThat(txRows.count { it.type == BalanceTxType.COMMISSION }).isEqualTo(1)
        assertThat(available(1L)).isEqualByComparingTo("104.50")
    }

    @Test
    fun `escrow under a board is seen while it is held and not once it is settled`() {
        val white = user(1L)
        val black = user(2L)
        seed(white, "100")
        seed(black, "100")
        val service = service()

        assertThat(service.holdsEscrow("lobby-1")).isFalse()

        service.reserve(white, "lobby-1", BigDecimal("10"))
        service.reserve(black, "lobby-1", BigDecimal("10"))

        assertThat(service.holdsEscrow("lobby-1")).isTrue()

        service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        assertThat(service.holdsEscrow("lobby-1")).isFalse()
    }

    @Test
    fun `with enforcement off nothing is ever held`() {
        val service = MoneyService(userBalanceRepository, balanceTransactionRepository, MoneyProperties(enforce = false))

        assertThat(service.holdsEscrow("lobby-1")).isFalse()
    }

    @Test
    fun `a settlement over no escrow says nothing was held`() {
        seed(user(1L), "100")
        seed(user(2L), "100")

        val summary = service().settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        assertThat(summary.settled).isFalse()
        assertThat(summary.heldNothing).isTrue()
    }

    @Test
    fun `with enforcement off an empty escrow is no anomaly`() {
        val service = MoneyService(userBalanceRepository, balanceTransactionRepository, MoneyProperties(enforce = false))

        val summary = service.settle("lobby-1", BigDecimal("10"), whiteUserId = 1L, blackUserId = 2L, winnerUserId = 1L)

        assertThat(summary.heldNothing).isFalse()
    }
}
