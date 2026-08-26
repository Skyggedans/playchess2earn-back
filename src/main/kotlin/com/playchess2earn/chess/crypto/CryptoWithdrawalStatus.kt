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
    ;

    companion object {
        /**
         * The states whose funds are still held in
         * [UserBalance.pendingAmount][com.playchess2earn.chess.money.UserBalance.pendingAmount]:
         * filed, not yet gone and not yet given back.
         *
         * One list rather than one per caller — reconciliation sums it across
         * every user and the balance endpoint sums it for one, and those two
         * answers disagreeing is exactly the bug nobody would notice.
         */
        val PENDING_STATUSES = listOf(REQUESTED, APPROVED, PROCESSING)
    }
}
