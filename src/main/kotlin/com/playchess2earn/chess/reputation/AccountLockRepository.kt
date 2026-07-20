package com.playchess2earn.chess.reputation

import org.springframework.data.jpa.repository.JpaRepository


interface AccountLockRepository : JpaRepository<AccountLock, Long> {
    /**
     * Every never-lifted lock for the user. Expiry is not a query predicate —
     * [AccountLock.isInForce] decides that, so a run-out term needs no sweeper.
     */
    fun findAllByUserIdAndLiftedAtIsNull(userId: Long): List<AccountLock>

    fun existsByCaseId(caseId: Long): Boolean
}
