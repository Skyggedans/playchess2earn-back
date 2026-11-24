package com.playchess2earn.chess.money

import com.playchess2earn.chess.money.dto.UserEarningsDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Date

/**
 * What "Total Winnings" counts, pinned one exclusion at a time.
 *
 * The type set is the whole of this service, and it is a product decision as
 * much as an arithmetic one — the header says "winnings", not net profit.
 * Widening it should mean editing a test that says why the type was out.
 */
class EarningsQueryServiceTest {
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)

    private fun service(): EarningsQueryService {
        given(balanceTransactionRepository.sumAmountByType(anyLong(), nn(any())))
            .willReturn(BigDecimal("120.00"))

        return EarningsQueryService(balanceTransactionRepository)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /**
     * The types the service actually asks the ledger for. Recorded off the call
     * rather than captured, because a Mockito captor on a `Collection<*>`
     * parameter loses the element type on the way back out.
     */
    private fun countedTypes(): Collection<BalanceTxType> {
        val asked = mutableListOf<BalanceTxType>()

        given(balanceTransactionRepository.sumAmountByType(anyLong(), nn(any())))
            .willAnswer { invocation ->
                @Suppress("UNCHECKED_CAST")
                asked += invocation.getArgument<Collection<BalanceTxType>>(1)

                BigDecimal("120.00")
            }

        EarningsQueryService(balanceTransactionRepository).lifetimeWinnings(7L)

        return asked
    }

    @Test
    fun `it sums the whole ledger for one user`() {
        val result: UserEarningsDto = service().lifetimeWinnings(7L)

        assertThat(result.userId).isEqualTo(7L)
        assertThat(result.totalUsd).isEqualByComparingTo("120.00")
        assertThat(result.currency).isEqualTo("USD")
    }

    @Test
    fun `it counts the seven ways a player is actually paid`() {
        // A promotion bonus counts once it converts (EG-815), never while held.
        assertThat(countedTypes()).containsExactlyInAnyOrder(
            BalanceTxType.GAME_WIN,
            BalanceTxType.PUZZLE_WIN,
            BalanceTxType.TOURNAMENT_WIN,
            BalanceTxType.REFERRAL_BONUS,
            BalanceTxType.MISSION_REWARD,
            BalanceTxType.FAIRPLAY_REFUND,
            BalanceTxType.PROMO_BONUS,
        )
    }

    @Test
    fun `escrow moves are not settlement`() {
        assertThat(countedTypes())
            .doesNotContain(BalanceTxType.GAME_RESERVE, BalanceTxType.GAME_RESERVE_RELEASE)
    }

    @Test
    fun `money brought is not money won`() {
        assertThat(countedTypes())
            .doesNotContain(BalanceTxType.CRYPTO_DEPOSIT, BalanceTxType.FIAT_DEPOSIT)
    }

    @Test
    fun `losses and the rake do not net the figure down`() {
        assertThat(countedTypes()).doesNotContain(
            BalanceTxType.GAME_LOSS,
            BalanceTxType.PUZZLE_LOSS,
            BalanceTxType.TOURNAMENT_LOSS,
            BalanceTxType.COMMISSION,
            BalanceTxType.CANCEL_PENALTY,
        )
    }

    @Test
    fun `a correction and a sanction are not winnings`() {
        assertThat(countedTypes())
            .doesNotContain(BalanceTxType.ADJUSTMENT, BalanceTxType.FAIRPLAY_CLAWBACK)
    }

    @Test
    fun `a brand's side of a sponsorship is the brand's, not the player's`() {
        assertThat(countedTypes())
            .doesNotContain(BalanceTxType.SPONSORSHIP_SPEND, BalanceTxType.SPONSORSHIP_FEE)
    }

    @Test
    fun `a moderator's review fee is pay for work, and the fine behind it is a sanction`() {
        // The Tribunal's fine pool moves three new ways (EG-667) and none of
        // them is a win: the fee is earned reviewing cases, the fine is a
        // penalty, and its return is the platform correcting itself.
        assertThat(countedTypes()).doesNotContain(
            BalanceTxType.MODERATOR_FEE,
            BalanceTxType.FAIRPLAY_FINE,
            BalanceTxType.FAIRPLAY_FINE_RETURN,
        )
    }

    @Test
    fun `what a moderator earned this month is the fine-pool rows since the first, UTC`() {
        val asked = mutableListOf<Pair<Collection<BalanceTxType>, Date>>()

        // Recorded off the call rather than captured, for the reason
        // [countedTypes] gives: a Mockito captor on a `Collection<*>` parameter
        // loses the element type on the way back out.
        given(balanceTransactionRepository.sumAmountSince(anyLong(), nn(any()), nn(any())))
            .willAnswer { invocation ->
                @Suppress("UNCHECKED_CAST")
                asked += invocation.getArgument<Collection<BalanceTxType>>(1) to invocation.getArgument<Date>(2)

                BigDecimal("18.50")
            }

        val earned = EarningsQueryService(balanceTransactionRepository).moderatorFeesThisMonth(7L)

        assertThat(earned).isEqualByComparingTo("18.50")

        val (types, since) = asked.single()

        assertThat(types).containsExactly(BalanceTxType.MODERATOR_FEE)

        // The card says "this month", so the window is the calendar month and
        // not a rolling 30 days — and it is UTC, the clock the ledger is
        // stamped in. A moderator in Kyiv reading it at 01:00 on the 1st sees
        // the month the rows belong to, not an hour of it.
        val expected =
            YearMonth
                .now(ZoneOffset.UTC)
                .atDay(1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()

        assertThat(since.toInstant()).isEqualTo(expected)
    }

    @Test
    fun `a corrupted ledger never renders a negative winnings figure`() {
        given(balanceTransactionRepository.sumAmountByType(anyLong(), nn(any())))
            .willReturn(BigDecimal("-40.00"))

        val service = EarningsQueryService(balanceTransactionRepository)

        assertThat(service.lifetimeWinnings(7L).totalUsd).isEqualByComparingTo("0")
    }
}
