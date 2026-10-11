package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal


class MoneyServiceTest {

    private val userBalanceRepository = mock(UserBalanceRepository::class.java)
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)

    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long) =
        User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun balance(user: User, available: String, pending: String = "0") =
        UserBalance(
            id = 100L,
            user = user,
            availableAmount = BigDecimal(available),
            pendingAmount = BigDecimal(pending),
        )

    private fun service(enforce: Boolean): MoneyService {
        given(userBalanceRepository.saveAndFlush(nn(any(UserBalance::class.java))))
            .willAnswer { inv -> inv.getArgument<UserBalance>(0) }

        return MoneyService(userBalanceRepository, balanceTransactionRepository, MoneyProperties(enforce = enforce))
    }

    // ---- enforce = false: preserves the old permissive-stub behaviour ----

    @Test
    fun `not enforcing - has money is always true and nothing is touched`() {
        val service = service(enforce = false)

        assertThat(service.hasMoneyOnBalance(user(1L), BigDecimal("999999"))).isTrue()

        service.reserve(user(1L), "lobby-1", BigDecimal("10"))
        service.cancelReserve("lobby-1")
        service.chargeCancelPenalty(user(1L), "lobby-1")

        verify(userBalanceRepository, never()).saveAndFlush(nn(any(UserBalance::class.java)))
        verify(balanceTransactionRepository, never()).save(nn(any(BalanceTransaction::class.java)))
    }

    // ---- enforce = true: real ledger ----

    @Test
    fun `has money reflects the available balance`() {
        val service = service(enforce = true)
        val user = user(1L)

        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(null)
        assertThat(service.hasMoneyOnBalance(user, BigDecimal("5"))).isFalse()

        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(balance(user, "10"))
        assertThat(service.hasMoneyOnBalance(user, BigDecimal("5"))).isTrue()
        assertThat(service.hasMoneyOnBalance(user, BigDecimal("15"))).isFalse()
    }

    @Test
    fun `reserve moves available to pending and records a negative reserve`() {
        val service = service(enforce = true)
        val user = user(1L)
        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(balance(user, "10"))

        service.reserve(user, "lobby-1", BigDecimal("4"))

        val savedBalance = ArgumentCaptor.forClass(UserBalance::class.java)
        verify(userBalanceRepository).saveAndFlush(nn(savedBalance.capture()))
        assertThat(savedBalance.value.availableAmount).isEqualByComparingTo("6")
        assertThat(savedBalance.value.pendingAmount).isEqualByComparingTo("4")

        val tx = ArgumentCaptor.forClass(BalanceTransaction::class.java)
        verify(balanceTransactionRepository).save(nn(tx.capture()))
        assertThat(tx.value.type).isEqualTo(BalanceTxType.GAME_RESERVE)
        assertThat(tx.value.amount).isEqualByComparingTo("-4")
        assertThat(tx.value.balanceAfter).isEqualByComparingTo("6")
        assertThat(tx.value.referenceType).isEqualTo("LobbyGame")
        assertThat(tx.value.referenceId).isEqualTo("lobby-1")
    }

    /**
     * A free board's stake (EG-528). Each player's reserve of 0.00 moved
     * nothing and buried the real escrow in every ledger view.
     */
    @Test
    fun `a zero stake is no reserve, whatever it is held under`() {
        val service = service(enforce = true)
        val user = user(1L)
        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(balance(user, "10"))

        service.reserve(user, "lobby-1", BigDecimal.ZERO)
        service.reserve(user, "lobby-1", BigDecimal("0.00"))
        service.reserve(user, MoneyService.REF_MATCHMAKING, "pairing-1", BigDecimal.ZERO)

        verify(userBalanceRepository, never()).saveAndFlush(nn(any(UserBalance::class.java)))
        verify(balanceTransactionRepository, never()).save(nn(any(BalanceTransaction::class.java)))
    }

    @Test
    fun `reserve beyond available is rejected and moves nothing`() {
        val service = service(enforce = true)
        val user = user(1L)
        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(balance(user, "3"))

        assertThatThrownBy { service.reserve(user, "lobby-1", BigDecimal("5")) }
            .isInstanceOf(ApiException::class.java)

        verify(userBalanceRepository, never()).saveAndFlush(nn(any(UserBalance::class.java)))
        verify(balanceTransactionRepository, never()).save(nn(any(BalanceTransaction::class.java)))
    }

    @Test
    fun `cancel reserve releases every still-held reserve for the lobby back to available`() {
        val service = service(enforce = true)
        val user = user(1L)

        val reserveRow = BalanceTransaction(
            user = user,
            type = BalanceTxType.GAME_RESERVE,
            amount = BigDecimal("-4"),
            balanceAfter = BigDecimal("6"),
            referenceType = "LobbyGame",
            referenceId = "lobby-1",
        )
        given(balanceTransactionRepository.findAllByReferenceTypeAndReferenceId("LobbyGame", "lobby-1"))
            .willReturn(listOf(reserveRow))
        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(balance(user, "6", "4"))

        service.cancelReserve("lobby-1")

        val savedBalance = ArgumentCaptor.forClass(UserBalance::class.java)
        verify(userBalanceRepository).saveAndFlush(nn(savedBalance.capture()))
        assertThat(savedBalance.value.availableAmount).isEqualByComparingTo("10")
        assertThat(savedBalance.value.pendingAmount).isEqualByComparingTo("0")

        val tx = ArgumentCaptor.forClass(BalanceTransaction::class.java)
        verify(balanceTransactionRepository).save(nn(tx.capture()))
        assertThat(tx.value.type).isEqualTo(BalanceTxType.GAME_RESERVE_RELEASE)
        assertThat(tx.value.amount).isEqualByComparingTo("4")
    }

    /**
     * A movement of its own, charged against its game (EG-528): it was a
     * COMMISSION row naming no game, which nothing could explain, refund or
     * reconcile, and which read as the house's fee on somebody's win.
     */
    @Test
    fun `the cancel penalty is its own movement, against the game, capped at available`() {
        val service = service(enforce = true)
        val user = user(1L)
        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(balance(user, "10"))

        service.chargeCancelPenalty(user, "lobby-1")

        val savedBalance = ArgumentCaptor.forClass(UserBalance::class.java)
        verify(userBalanceRepository).saveAndFlush(nn(savedBalance.capture()))
        assertThat(savedBalance.value.availableAmount).isEqualByComparingTo("9")

        val tx = ArgumentCaptor.forClass(BalanceTransaction::class.java)
        verify(balanceTransactionRepository).save(nn(tx.capture()))
        assertThat(tx.value.type.name).isEqualTo("CANCEL_PENALTY")
        assertThat(tx.value.amount).isEqualByComparingTo("-1")
        assertThat(tx.value.referenceType).isEqualTo("LobbyGame")
        assertThat(tx.value.referenceId).isEqualTo("lobby-1")
    }

    @Test
    fun `the cancel penalty takes what is there, and writes nothing when there is nothing`() {
        val service = service(enforce = true)
        val user = user(1L)

        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(balance(user, "0.40"))
        service.chargeCancelPenalty(user, "lobby-1")

        val tx = ArgumentCaptor.forClass(BalanceTransaction::class.java)
        verify(balanceTransactionRepository).save(nn(tx.capture()))
        assertThat(tx.value.amount).isEqualByComparingTo("-0.40")

        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD")).willReturn(balance(user, "0"))
        service.chargeCancelPenalty(user, "lobby-1")

        verify(balanceTransactionRepository).save(nn(any(BalanceTransaction::class.java)))
    }
}
