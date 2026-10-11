package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * How much of a limit a player has used, read from the ledger.
 *
 * The ledger and not `crypto`, for two reasons. It is the only deposit fact
 * this module can read without a `responsible <-> crypto` cycle, and it is what
 * the screen actually claims: "$450 of $500 **deposited** since midnight", not
 * requested. A deposit that confirms after its window closed therefore counts
 * against the window it LANDS in, and is never refused — on-chain money is
 * always credited, and nothing here changes that. **The deposit cap caps what
 * arrives, not what is asked for.**
 */
@Service
class ResponsibleUsageService(
    private val balanceTransactionRepository: BalanceTransactionRepository,
) {
    /** What [field] has consumed so far this period; null for a stake cap. */
    fun usedUsd(userId: Long, field: ResponsibleLimitField, now: Instant): BigDecimal? {
        val period = field.period ?: return null
        val since = Date.from(ResponsibleWindows.start(period, now))

        return when (field.kind) {
            ResponsibleLimitKind.DEPOSIT -> depositedSince(userId, since)
            ResponsibleLimitKind.LOSS -> lostSince(userId, since)
            ResponsibleLimitKind.STAKE -> null
        }
    }

    fun depositedSince(userId: Long, since: Date): BigDecimal =
        balanceTransactionRepository.sumAmountSince(userId, DEPOSIT_TYPES, since)

    /**
     * Net losses since [since], floored at zero: a winning window is no loss at
     * all, never a credit against the next one.
     */
    fun lostSince(userId: Long, since: Date): BigDecimal =
        netResultSince(userId, since).negate().max(BigDecimal.ZERO)

    /** Signed: negative is down. What the reality-check reminder prints. */
    fun netResultSince(userId: Long, since: Date): BigDecimal =
        balanceTransactionRepository.sumAmountSince(userId, SETTLEMENT_TYPES, since)

    /**
     * Money games settled since [since].
     *
     * Counted over [GAME_COUNT_TYPES], which is [SETTLEMENT_TYPES] minus
     * `COMMISSION`: commission adds a SECOND row for a winner, so counting it
     * would double the games while correctly reducing the net. Minus
     * `CANCEL_PENALTY` too, which was a COMMISSION row until EG-528.
     */
    fun moneyGamesSince(userId: Long, since: Date): Long =
        balanceTransactionRepository.countSince(userId, GAME_COUNT_TYPES, since)

    companion object {
        /** Money in. Nothing else adds to what a deposit cap counts. */
        val DEPOSIT_TYPES = listOf(
            BalanceTxType.CRYPTO_DEPOSIT,
            BalanceTxType.FIAT_DEPOSIT,
        )

        /**
         * Settlement, and only settlement.
         *
         * `GAME_RESERVE` / `GAME_RESERVE_RELEASE` are escrow and are excluded:
         * with them in, a player reads as "down $25" the instant they post a
         * stake and "even" once it settles, which is a loss limit that fires on
         * ENTERING a game. `CRYPTO_*` / `FIAT_*` are excluded because moving
         * your own money is not a loss, and `REFERRAL_BONUS` / `ADJUSTMENT`
         * because neither came from play.
         */
        val SETTLEMENT_TYPES = listOf(
            BalanceTxType.GAME_WIN,
            BalanceTxType.GAME_LOSS,
            BalanceTxType.PUZZLE_WIN,
            BalanceTxType.PUZZLE_LOSS,
            BalanceTxType.TOURNAMENT_WIN,
            BalanceTxType.TOURNAMENT_LOSS,
            BalanceTxType.COMMISSION,
            // The cancel penalty was a COMMISSION row until EG-528; counted as
            // one still, so no limit moves.
            BalanceTxType.CANCEL_PENALTY,
        )

        val GAME_COUNT_TYPES = SETTLEMENT_TYPES - BalanceTxType.COMMISSION - BalanceTxType.CANCEL_PENALTY
    }
}
