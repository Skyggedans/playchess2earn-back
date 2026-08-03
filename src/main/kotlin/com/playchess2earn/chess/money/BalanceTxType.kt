package com.playchess2earn.chess.money

/**
 * Every kind of movement the balance ledger records. One shared enum across
 * crypto, fiat, game play and manual corrections so a single
 * [BalanceTransaction] table is the whole audit trail.
 *
 * Adding a value here REQUIRES a Flyway migration widening the
 * `balance_transactions.type` CHECK constraint (DROP + re-ADD with the full set,
 * V21/V29 pattern) — `ddl-auto=update` will not touch the constraint and inserts
 * of the new value would fail.
 */
enum class BalanceTxType {
    CRYPTO_DEPOSIT,
    CRYPTO_WITHDRAWAL,
    FIAT_DEPOSIT,
    FIAT_WITHDRAWAL,
    GAME_RESERVE,
    GAME_RESERVE_RELEASE,
    GAME_WIN,
    GAME_LOSS,
    PUZZLE_WIN,
    PUZZLE_LOSS,
    TOURNAMENT_WIN,
    TOURNAMENT_LOSS,
    COMMISSION,
    REFERRAL_BONUS,
    ADJUSTMENT,
}
