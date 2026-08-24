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
import org.mockito.Mockito.verify
import java.math.BigDecimal

/**
 * Paying one person out of somebody else's escrow, a slice at a time.
 *
 * Every other pot here settles once, for everybody, at the same moment. A
 * sponsor's mission budget does the opposite — it drips out to individual
 * players over the life of an event — so this is the one primitive that has to
 * leave a hold standing after it pays.
 */
class MoneyServicePayFromReserveTest {
    private val userBalanceRepository = mock(UserBalanceRepository::class.java)
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)

    private val brand = user(1L)
    private val player = user(2L)

    private val reference = MoneyService.REF_SPONSORSHIP
    private val campaignId = "42"

    private fun service(isEnforced: Boolean = true) = MoneyService(
        userBalanceRepository,
        balanceTransactionRepository,
        MoneyProperties(enforce = isEnforced),
    )

    @Test
    fun `a payout releases a slice of the hold and moves it to the player`() {
        stubEscrow(brand to "400.00")
        stubBalances(brand, player)

        val isPaid = pay(BigDecimal("2.00"))

        assertThat(isPaid).isTrue()

        val rows = recorded()

        // The release rides GAME_RESERVE_RELEASE — the type `heldByUser` counts
        // — so the remaining hold stays computable after this.
        assertThat(rows.single { it.type == BalanceTxType.GAME_RESERVE_RELEASE }.amount)
            .isEqualByComparingTo("2.00")

        assertThat(rows.single { it.type == BalanceTxType.SPONSORSHIP_SPEND }.amount)
            .isEqualByComparingTo("-2.00")

        assertThat(rows.single { it.type == BalanceTxType.MISSION_REWARD }.amount)
            .isEqualByComparingTo("2.00")
    }

    @Test
    fun `the brand's side nets to nothing available, only pending`() {
        // Release puts 2.00 back into available, the debit takes it out again.
        // The money left the pending column, which is where it was held.
        stubEscrow(brand to "400.00")
        stubBalances(brand, player)

        pay(BigDecimal("2.00"))

        val brandRows = recorded().filter { it.user.id == brand.id }

        assertThat(brandRows.fold(BigDecimal.ZERO) { total, row -> total.add(row.amount) })
            .isEqualByComparingTo("0.00")
    }

    @Test
    fun `a hold too small to cover the reward moves nothing at all`() {
        // This refusal is what turns an over-committed mission into an honest
        // "exhausted" rather than a payment from money that is not there.
        // Clamping would quietly pay a different number than the player was
        // shown.
        stubEscrow(brand to "1.00")
        stubBalances(brand, player)

        assertThat(pay(BigDecimal("2.00"))).isFalse()
        assertThat(recorded()).isEmpty()
    }

    @Test
    fun `an exhausted hold pays nobody`() {
        stubEscrow()
        stubBalances(brand, player)

        assertThat(pay(BigDecimal("2.00"))).isFalse()
        assertThat(recorded()).isEmpty()
    }

    @Test
    fun `a hold drained by earlier payouts is what is left, not what was put in`() {
        // 400 reserved, 398 already released to other players: two left, and
        // the next 2.00 payout is the last one that can go through.
        stubEscrow(brand to "400.00", released = brand to "398.00")
        stubBalances(brand, player)

        assertThat(pay(BigDecimal("2.00"))).isTrue()

        stubEscrow(brand to "400.00", released = brand to "400.00")

        assertThat(pay(BigDecimal("2.00"))).isFalse()
    }

    @Test
    fun `a zero reward is refused rather than written as an empty row`() {
        stubEscrow(brand to "400.00")
        stubBalances(brand, player)

        assertThat(pay(BigDecimal.ZERO)).isFalse()
        assertThat(recorded()).isEmpty()
    }

    @Test
    fun `with money off it succeeds and moves nothing`() {
        // Same shape as every other primitive here: the caller's state machine
        // still advances so the feature is testable with enforcement off, and
        // no ledger row is written.
        assertThat(service(isEnforced = false).payFromReserve(
            holderUserId = brand.id!!,
            referenceType = reference,
            referenceId = campaignId,
            toUser = player,
            amount = BigDecimal("2.00"),
            debitType = BalanceTxType.SPONSORSHIP_SPEND,
            creditType = BalanceTxType.MISSION_REWARD,
        )).isTrue()

        assertThat(recorded()).isEmpty()
    }

    private fun pay(amount: BigDecimal): Boolean = service().payFromReserve(
        holderUserId = brand.id!!,
        referenceType = reference,
        referenceId = campaignId,
        toUser = player,
        amount = amount,
        debitType = BalanceTxType.SPONSORSHIP_SPEND,
        creditType = BalanceTxType.MISSION_REWARD,
    )

    private fun stubEscrow(
        vararg holds: Pair<User, String>,
        released: Pair<User, String>? = null,
    ) {
        val rows = holds.map { (user, amount) ->
            BalanceTransaction(
                user = user,
                type = BalanceTxType.GAME_RESERVE,
                amount = BigDecimal(amount).negate(),
                balanceAfter = BigDecimal.ZERO,
                referenceType = reference,
                referenceId = campaignId,
            )
        } + listOfNotNull(
            released?.let { (user, amount) ->
                BalanceTransaction(
                    user = user,
                    type = BalanceTxType.GAME_RESERVE_RELEASE,
                    amount = BigDecimal(amount),
                    balanceAfter = BigDecimal.ZERO,
                    referenceType = reference,
                    referenceId = campaignId,
                )
            },
        )

        given(balanceTransactionRepository.findAllByReferenceTypeAndReferenceId(reference, campaignId))
            .willReturn(rows)
    }

    private fun stubBalances(vararg users: User) {
        users.forEach { user ->
            given(userBalanceRepository.findByUserIdAndCurrency(user.id!!, "USD"))
                .willReturn(
                    UserBalance(
                        id = user.id,
                        user = user,
                        availableAmount = BigDecimal("100.00"),
                        pendingAmount = BigDecimal("400.00"),
                    ),
                )
        }

        given(userBalanceRepository.saveAndFlush(nn(ArgumentMatchers.any(UserBalance::class.java))))
            .willAnswer { it.arguments[0] }
    }

    private fun recorded(): List<BalanceTransaction> {
        val captor = ArgumentCaptor.forClass(BalanceTransaction::class.java)

        verify(balanceTransactionRepository, atLeast(0)).save(nn(captor.capture()))

        return captor.allValues
    }

    private fun user(id: Long) = User(
        id = id,
        email = "p$id@example.com",
        nickname = "player$id",
        roles = listOf(UserRole.USER),
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
