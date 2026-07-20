package com.playchess2earn.chess.crypto


/**
 * Lifecycle of an outgoing withdrawal. Requested by the user (funds held in
 * pending), approved (manually or auto under threshold), broadcast, then
 * completed once the transaction confirms. [REJECTED] and [FAILED] are terminal
 * and return the held funds.
 *
 * Adding a value needs a Flyway migration widening the
 * `crypto_withdrawals.status` CHECK (V21/V29 pattern) — ddl-auto will not.
 */
enum class CryptoWithdrawalStatus {
    REQUESTED,
    APPROVED,
    PROCESSING,
    COMPLETED,
    REJECTED,
    FAILED,
}
