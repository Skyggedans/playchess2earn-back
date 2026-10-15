package com.playchess2earn.chess.crypto

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.persistence.PersistenceContext

/**
 * A withdrawal read under its row lock — the half of
 * [CryptoWithdrawalRepository] a derived or `@Query` method cannot express.
 */
interface CryptoWithdrawalRowLock {
    /**
     * The withdrawal with its row locked until the transaction ends, holding
     * what the database holds once the lock is granted; null when there is no
     * such withdrawal.
     *
     * An admin's approve or reject and the clock's release of a timed hold
     * read the withdrawal through this before they check its status, so of two
     * decisions on one withdrawal the second waits here for the first to
     * commit, then sees its outcome (EG-581). Read without it, both read
     * REQUESTED and the second saved its copy over the first's: an approve
     * written over a reject that had already handed the money back, and the
     * money refunded and then sent.
     *
     * Locked first and read after, as the lobby's row lock does (EG-507): a
     * `@Lock` query hands back the instance the persistence context already
     * holds, as it was before the wait.
     */
    fun findByIdForUpdate(id: Long): CryptoWithdrawal?
}

class CryptoWithdrawalRowLockImpl(
    @PersistenceContext private val entityManager: EntityManager,
) : CryptoWithdrawalRowLock {
    override fun findByIdForUpdate(id: Long): CryptoWithdrawal? =
        entityManager.find(CryptoWithdrawal::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }
}
