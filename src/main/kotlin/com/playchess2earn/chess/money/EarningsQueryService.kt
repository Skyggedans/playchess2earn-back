package com.playchess2earn.chess.money

import com.playchess2earn.chess.money.dto.UserEarningsDto
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Date

/**
 * The "Total Winnings" figure on a public profile.
 *
 * One indexed SUM per profile load, uncached on purpose: a cache here would
 * have to be evicted on every settlement, every referral payout and every
 * mission reward — more machinery than the query costs, on a page that already
 * makes five other calls.
 */
@Service
class EarningsQueryService(
    private val balanceTransactionRepository: BalanceTransactionRepository,
) {
    @Transactional(readOnly = true)
    fun lifetimeWinnings(userId: Long): UserEarningsDto =
        UserEarningsDto(
            userId = userId,
            // Clamped, because a header that renders a negative "winnings" is
            // worse than one that renders zero. Nothing in [WINNINGS] is
            // written negative today; this is a guard, not arithmetic.
            totalUsd = balanceTransactionRepository.sumAmountByType(userId, WINNINGS).max(BigDecimal.ZERO),
        )

    /**
     * What the Tribunal's fine pool has paid [userId] this calendar month — the
     * figure on a moderator's own status card (EG-667).
     *
     * The calendar month in UTC, not a rolling thirty days: the card says "this
     * month", and UTC is the clock every ledger row is stamped in, so the window
     * and the rows it sums agree by construction.
     *
     * Here rather than in `tribunal` because this is a ledger question, and
     * `EarningsQueryService` is where this codebase asks them. One indexed SUM
     * per moderator-status load, uncached for the same reason
     * [lifetimeWinnings] is.
     */
    @Transactional(readOnly = true)
    fun moderatorFeesThisMonth(userId: Long): BigDecimal =
        balanceTransactionRepository.sumAmountSince(
            userId,
            listOf(BalanceTxType.MODERATOR_FEE),
            Date.from(
                YearMonth
                    .now(ZoneOffset.UTC)
                    .atDay(1)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant(),
            ),
        )

    private companion object {
        /**
         * What counts as having been *won*, and what deliberately does not.
         *
         * - `GAME_RESERVE` / `GAME_RESERVE_RELEASE` — escrow, not settlement;
         *   `sumAmountSince`'s own doc says including them reads as a loss the
         *   moment a stake is posted.
         * - `CRYPTO_DEPOSIT` / `FIAT_DEPOSIT` — money brought, not won.
         * - the `*_LOSS` values, `COMMISSION` and `CANCEL_PENALTY` — the label is "Total
         *   Winnings", not net P&L. A losing player rendering a negative figure
         *   under a gold coin is a different product.
         * - `ADJUSTMENT` — a manual correction is not a win.
         * - `FAIRPLAY_CLAWBACK` — negative, and a sanction.
         * - `SPONSORSHIP_SPEND` / `SPONSORSHIP_FEE` — a brand's money moving.
         *   The player's side of a mission is `MISSION_REWARD`, which does count.
         * - `MODERATOR_FEE` — a wage, not a win: it is paid for reviewing cases,
         *   and it belongs under [moderatorFeesThisMonth]. `FAIRPLAY_FINE` is a
         *   sanction and `FAIRPLAY_FINE_RETURN` the platform correcting itself,
         *   on the same terms as the clawback and its return.
         *
         * No double counting: `GAME_WIN` is already written net of the rake.
         */
        val WINNINGS =
            listOf(
                BalanceTxType.GAME_WIN,
                BalanceTxType.PUZZLE_WIN,
                BalanceTxType.TOURNAMENT_WIN,
                BalanceTxType.REFERRAL_BONUS,
                BalanceTxType.MISSION_REWARD,
                BalanceTxType.FAIRPLAY_REFUND,
                BalanceTxType.PROMO_BONUS,
            )
    }
}
