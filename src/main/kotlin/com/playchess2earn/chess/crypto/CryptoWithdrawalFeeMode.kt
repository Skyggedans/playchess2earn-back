package com.playchess2earn.chess.crypto


/**
 * Which side of the amount the withdrawal fee was taken from.
 *
 * [ADDED] is the historical meaning: the fee sat on top, `totalChargeUsd` was
 * `amountUsd + feeUsd`, and the chain carried `amount` in full. [DEDUCTED] is
 * the current one: `totalChargeUsd` equals `amountUsd` and the chain carries
 * `amount - feeUsd`.
 *
 * Both live in the table forever. A completed payout is history and must never
 * be re-read under rules that did not exist when it was made, so every row
 * records which meaning it was written under instead of the reader guessing
 * from the numbers.
 *
 * Adding a value needs a Flyway migration widening the
 * `crypto_withdrawals.fee_mode` CHECK (V21/V29 pattern) — ddl-auto will not.
 */
enum class CryptoWithdrawalFeeMode {
    ADDED,
    DEDUCTED,
}
