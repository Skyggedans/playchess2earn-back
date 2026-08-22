package com.playchess2earn.chess.reputation

import org.springframework.data.jpa.repository.JpaRepository


interface AccountLockRepository : JpaRepository<AccountLock, Long> {
    /**
     * Every never-lifted lock for the user. Expiry is not a query predicate —
     * [AccountLock.isInForce] decides that, so a run-out term needs no sweeper.
     */
    fun findAllByUserIdAndLiftedAtIsNull(userId: Long): List<AccountLock>

    fun existsByCaseId(caseId: Long): Boolean

    /**
     * The standing lock a case created, if it created one and it has not been
     * lifted. Keyed by case rather than by user because `uq_account_locks_case`
     * guarantees at most one row per case, and an appeal knows which case it
     * overturned — not which of the player's locks that case produced.
     */
    fun findByCaseIdAndLiftedAtIsNull(caseId: Long): AccountLock?
}
