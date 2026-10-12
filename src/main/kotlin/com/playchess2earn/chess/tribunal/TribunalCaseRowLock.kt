package com.playchess2earn.chess.tribunal

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.persistence.PersistenceContext

/**
 * A case read under its row lock — the half of [TribunalCaseRepository] a
 * derived or `@Query` method cannot express.
 */
interface TribunalCaseRowLock {
    /**
     * The case with its row locked until the transaction ends, holding what
     * the database holds once the lock is granted; null when there is no such
     * case.
     *
     * A vote and the timeout sweep read the case through this before they
     * count anything, so of two that would resolve it the second waits here
     * for the first to commit, then sees the case resolved and backs out — and
     * of the last two votes, the second counts the first's (EG-531). Read
     * without it, both read OPEN: the verdict was applied twice, or the
     * sweep's dismissal written over the panel's conviction, or neither vote
     * resolved and the case waited out its term.
     *
     * Locked first and read after, as the lobby's row lock does (EG-507): a
     * `@Lock` query hands back the instance the persistence context already
     * holds, as it was before the wait.
     */
    fun findByIdForUpdate(id: Long): TribunalCase?
}

class TribunalCaseRowLockImpl(
    @PersistenceContext private val entityManager: EntityManager,
) : TribunalCaseRowLock {
    override fun findByIdForUpdate(id: Long): TribunalCase? =
        entityManager.find(TribunalCase::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }
}
