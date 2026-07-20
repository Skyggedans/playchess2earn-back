package com.playchess2earn.chess.crypto


/**
 * Lifecycle of an incoming deposit. Detected on-chain, held until it has enough
 * confirmations, credited to the USD ledger, then swept off the user's address
 * to the hot wallet. [FAILED] is terminal (reorg or processing error).
 *
 * Adding a value needs a Flyway migration widening the `crypto_deposits.status`
 * CHECK (V21/V29 pattern) — ddl-auto will not.
 */
enum class CryptoDepositStatus {
    DETECTED,
    CONFIRMED,
    CREDITED,
    SWEEPING,
    SWEPT,
    FAILED,
}
