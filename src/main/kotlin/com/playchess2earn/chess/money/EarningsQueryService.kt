package com.playchess2earn.chess.money

import com.playchess2earn.chess.money.dto.UserEarningsDto
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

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
            )
    }
}
