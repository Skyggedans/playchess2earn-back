package com.playchess2earn.chess.tournament

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.persistence.PersistenceContext

/**
 * A tournament read under its row lock — the half of [TournamentRepository] a
 * derived or `@Query` method cannot express.
 */
interface TournamentRowLock {
    /**
     * The tournament with its row locked until the transaction ends, holding
     * what the database holds once the lock is granted; null when there is no
     * such tournament.
     *
     * Every request that gives escrow back under an event reads it through
     * this, so of a withdrawal and a cancellation the second waits here for
     * the first to commit and then sees what it wrote. Read without the lock,
     * both found SCHEDULED: `leave` released the player's entry while the
     * cancellation's settlement released every entrant's, and the one fee came
     * back twice — or the two refunds met on the balance row and whichever
     * wrote second died on its optimistic lock, taking a whole cancellation
     * down with it (EG-625).
     *
     * It also serializes a withdrawal against the lifecycle's own cancellation
     * of an underfilled event, whose `transition` takes this row as it writes
     * it.
     *
     * Locked first and read after, as the lobby's row lock does (EG-507): a
     * `@Lock` query hands back the instance the persistence context already
     * holds, as it was before the wait.
     */
    fun findByIdForUpdate(id: String): Tournament?
}

class TournamentRowLockImpl(
    @PersistenceContext private val entityManager: EntityManager,
) : TournamentRowLock {
    override fun findByIdForUpdate(id: String): Tournament? =
        entityManager.find(Tournament::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }
}
