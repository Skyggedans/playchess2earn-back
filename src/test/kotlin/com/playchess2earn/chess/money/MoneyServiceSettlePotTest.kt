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

    @Test
    fun aPerUserTypeOverrideRelabelsOnlyThatUsersRow() {
        // A pot can hold money from somebody who is not a player: a brand's
        // prize contribution is entered against its billing member. Booking
        // that as TOURNAMENT_LOSS would tell a paid dashboard the brand lost a
        // tournament it never entered.
        stubEscrow(alice to "10.00", bob to "300.00", reference = MoneyService.REF_TOURNAMENT, id = "t-1")
        stubBalances(alice, bob)

        service().settlePot(
            referenceType = MoneyService.REF_TOURNAMENT,
            referenceId = "t-1",
            entries = mapOf(1L to BigDecimal("10.00"), 2L to BigDecimal("300.00")),
            payouts = mapOf(1L to BigDecimal("290.00")),
            winType = BalanceTxType.TOURNAMENT_WIN,
            lossType = BalanceTxType.TOURNAMENT_LOSS,
            types = mapOf(2L to BalanceTxType.SPONSORSHIP_SPEND),
        )

        val rows = recorded().filter { it.type != BalanceTxType.GAME_RESERVE_RELEASE }

        assertThat(rows.single { it.type == BalanceTxType.TOURNAMENT_WIN }.amount)
            .isEqualByComparingTo("280.00")
        assertThat(rows.single { it.type == BalanceTxType.SPONSORSHIP_SPEND }.amount)
            .isEqualByComparingTo("-300.00")
        assertThat(rows.none { it.type == BalanceTxType.TOURNAMENT_LOSS }).isTrue()
    }

    @Test
    fun anOverrideForSomebodyWhoBreaksEvenWritesNothing() {
        // The organizer who is also the brand's billing member nets to one row,
        // and one row cannot carry two types. Nothing is written, so nothing is
        // mislabelled.
        stubEscrow(alice to "10.00", reference = MoneyService.REF_TOURNAMENT, id = "t-1")
        stubBalances(alice)

        service().settlePot(
            referenceType = MoneyService.REF_TOURNAMENT,
            referenceId = "t-1",
            entries = mapOf(1L to BigDecimal("10.00")),
            payouts = mapOf(1L to BigDecimal("10.00")),
            winType = BalanceTxType.TOURNAMENT_WIN,
            lossType = BalanceTxType.TOURNAMENT_LOSS,
            types = mapOf(1L to BalanceTxType.SPONSORSHIP_SPEND),
        )

        assertThat(recorded().filter { it.type != BalanceTxType.GAME_RESERVE_RELEASE }).isEmpty()
    }

    @Test
    fun settlingWithNoOverridesBehavesExactlyAsBefore() {
        // Every existing caller passes nothing. The default must be inert.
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

        val rows = recorded().filter { it.type != BalanceTxType.GAME_RESERVE_RELEASE }

        assertThat(rows.map { it.type })
            .containsExactlyInAnyOrder(BalanceTxType.PUZZLE_WIN, BalanceTxType.PUZZLE_LOSS)
    }

    private fun stubEscrow(
        vararg holds: Pair<User, String>,
        reference: String = MoneyService.REF_PUZZLE_SESSION,
        id: String = sessionId,
    ) {
        given(
            balanceTransactionRepository.findAllByReferenceTypeAndReferenceId(reference, id),
        ).willReturn(
            holds.map { (user, amount) ->
                BalanceTransaction(
                    user = user,
                    type = BalanceTxType.GAME_RESERVE,
                    amount = BigDecimal(amount).negate(),
                    balanceAfter = BigDecimal.ZERO,
                    referenceType = reference,
                    referenceId = id,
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
