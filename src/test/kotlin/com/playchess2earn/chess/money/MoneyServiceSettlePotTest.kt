package com.playchess2earn.chess.money

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal

/**
 * The n-player pot settlement behind paid puzzle modes, and the guarantee that
 * generalising the escrow reference type left the game path alone.
 */
class MoneyServiceSettlePotTest {
    private val userBalanceRepository = mock(UserBalanceRepository::class.java)
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)

    private fun service(isEnforced: Boolean = true) =
        MoneyService(
            userBalanceRepository,
            balanceTransactionRepository,
            MoneyProperties(enforce = isEnforced),
        )

    private val alice = user(1L)
    private val bob = user(2L)

    private val sessionId = "pz-1"

    @Test
    fun releasesEveryEscrowThenAppliesTheSignedNet() {
        stubEscrow(alice to "10.00", bob to "10.00")
        stubBalances(alice, bob)

        service().settlePot(
            referenceType = MoneyService.REF_PUZZLE_SESSION,
            referenceId = sessionId,
            entries = mapOf(1L to BigDecimal("10.00"), 2L to BigDecimal("10.00")),
            payouts = mapOf(1L to BigDecimal("18.00")),
            winType = BalanceTxType.PUZZLE_WIN,
            lossType = BalanceTxType.PUZZLE_LOSS,
        )

        val rows = recorded()

        // Two releases, then one win and one loss — the escrow always comes home
        // before the wager is charged, so no ledger row is a zero.
        assertThat(rows.count { it.type == BalanceTxType.GAME_RESERVE_RELEASE }).isEqualTo(2)
        assertThat(rows.single { it.type == BalanceTxType.PUZZLE_WIN }.amount).isEqualByComparingTo("8.00")
        assertThat(rows.single { it.type == BalanceTxType.PUZZLE_LOSS }.amount).isEqualByComparingTo("-10.00")
    }

    @Test
    fun theHouseKeepsTheDifferenceBetweenWhatIsDebitedAndCredited() {
        stubEscrow(alice to "10.00", bob to "10.00")
        stubBalances(alice, bob)

        service().settlePot(
            referenceType = MoneyService.REF_PUZZLE_SESSION,
            referenceId = sessionId,
            entries = mapOf(1L to BigDecimal("10.00"), 2L to BigDecimal("10.00")),
            payouts = mapOf(1L to BigDecimal("18.00")),
            winType = BalanceTxType.PUZZLE_WIN,
            lossType = BalanceTxType.PUZZLE_LOSS,
        )

        val wager =
            recorded()
                .filter { it.type == BalanceTxType.PUZZLE_WIN || it.type == BalanceTxType.PUZZLE_LOSS }
                .fold(BigDecimal.ZERO) { acc, row -> acc.add(row.amount) }

        // 20 in, 18 out: the 2.00 rake never leaves as a credit.
        assertThat(wager).isEqualByComparingTo("-2.00")
    }

    @Test
    fun aParticipantWhoBreaksEvenGetsNoLedgerRowAtAll() {
        stubEscrow(alice to "10.00")
        stubBalances(alice)

        service().settlePot(
            referenceType = MoneyService.REF_PUZZLE_SESSION,
            referenceId = sessionId,
            entries = mapOf(1L to BigDecimal("10.00")),
            payouts = mapOf(1L to BigDecimal("10.00")),
            winType = BalanceTxType.PUZZLE_WIN,
            lossType = BalanceTxType.PUZZLE_LOSS,
        )

        assertThat(recorded().filter { it.type != BalanceTxType.GAME_RESERVE_RELEASE }).isEmpty()
    }

    @Test
    fun aSecondSettlementIsANoOpBecauseThereIsNoEscrowLeft() {
        // The idempotency guarantee a retry or a second node depends on.
        stubEscrow()

        service().settlePot(
            referenceType = MoneyService.REF_PUZZLE_SESSION,
            referenceId = sessionId,
            entries = mapOf(1L to BigDecimal("10.00")),
            payouts = mapOf(1L to BigDecimal("18.00")),
            winType = BalanceTxType.PUZZLE_WIN,
            lossType = BalanceTxType.PUZZLE_LOSS,
        )

        verify(userBalanceRepository, never()).saveAndFlush(nn(ArgumentMatchers.any(UserBalance::class.java)))
    }

    @Test
    fun withEnforcementOffNothingMovesAtAll() {
        // The production default. A puzzle payout must not be the one path that
        // quietly moves real money with enforcement disabled.
        service(isEnforced = false).settlePot(
            referenceType = MoneyService.REF_PUZZLE_SESSION,
            referenceId = sessionId,
            entries = mapOf(1L to BigDecimal("10.00")),
            payouts = mapOf(1L to BigDecimal("18.00")),
            winType = BalanceTxType.PUZZLE_WIN,
            lossType = BalanceTxType.PUZZLE_LOSS,
        )

        verify(userBalanceRepository, never()).saveAndFlush(nn(ArgumentMatchers.any(UserBalance::class.java)))
        verify(balanceTransactionRepository, never()).save(nn(ArgumentMatchers.any(BalanceTransaction::class.java)))
    }

    @Test
    fun escrowUnderOneReferenceTypeIsInvisibleToAnother() {
        // A puzzle session must never be able to release a game's escrow.
        given(
            balanceTransactionRepository.findAllByReferenceTypeAndReferenceId(
                MoneyService.REF_PUZZLE_SESSION,
                sessionId,
            ),
        ).willReturn(emptyList())

        service().cancelReserve(MoneyService.REF_PUZZLE_SESSION, sessionId)

        verify(balanceTransactionRepository)
            .findAllByReferenceTypeAndReferenceId(MoneyService.REF_PUZZLE_SESSION, sessionId)
        verify(balanceTransactionRepository, never())
            .findAllByReferenceTypeAndReferenceId(MoneyService.REF_LOBBY_GAME, sessionId)
    }

    @Test
    fun theGameShorthandStillEscrowsUnderTheLobbyReferenceType() {
        given(userBalanceRepository.findByUserIdAndCurrency(1L, "USD"))
            .willReturn(UserBalance(id = 11L, user = alice, availableAmount = BigDecimal("50.00")))
        given(userBalanceRepository.saveAndFlush(nn(ArgumentMatchers.any(UserBalance::class.java))))
            .willAnswer { it.arguments[0] }

        service().reserve(alice, "lobby-1", BigDecimal("10.00"))

        val row = recorded().single()

        assertThat(row.type).isEqualTo(BalanceTxType.GAME_RESERVE)
        assertThat(row.referenceType).isEqualTo(MoneyService.REF_LOBBY_GAME)
        assertThat(row.referenceId).isEqualTo("lobby-1")
    }

    private fun stubEscrow(vararg holds: Pair<User, String>) {
        given(
            balanceTransactionRepository.findAllByReferenceTypeAndReferenceId(
                MoneyService.REF_PUZZLE_SESSION,
                sessionId,
            ),
        ).willReturn(
            holds.map { (user, amount) ->
                BalanceTransaction(
                    user = user,
                    type = BalanceTxType.GAME_RESERVE,
                    amount = BigDecimal(amount).negate(),
                    balanceAfter = BigDecimal.ZERO,
                    referenceType = MoneyService.REF_PUZZLE_SESSION,
                    referenceId = sessionId,
                )
            },
        )
    }

    private fun stubBalances(vararg users: User) {
        users.forEach { user ->
            given(userBalanceRepository.findByUserIdAndCurrency(user.id!!, "USD"))
                .willReturn(UserBalance(id = user.id, user = user, availableAmount = BigDecimal("100.00")))
        }

        given(userBalanceRepository.saveAndFlush(nn(ArgumentMatchers.any(UserBalance::class.java))))
            .willAnswer { it.arguments[0] }
    }

    private fun recorded(): List<BalanceTransaction> {
        val captor = ArgumentCaptor.forClass(BalanceTransaction::class.java)

        verify(balanceTransactionRepository, org.mockito.Mockito.atLeast(0)).save(nn(captor.capture()))

        return captor.allValues
    }

    private fun user(id: Long) =
        User(
            id = id,
            email = "p$id@example.com",
            nickname = "player$id",
            roles = listOf(UserRole.USER),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
