package com.playchess2earn.chess.sponsor

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.persistence.PersistenceContext

/**
 * A brand read under its row lock — the half of [SponsorRepository] a derived
 * or `@Query` method cannot express.
 */
interface SponsorRowLock {
    /**
     * The brand with its row locked until the transaction ends, holding what
     * the database holds once the lock is granted; null when there is no such
     * brand.
     *
     * Adding events to a campaign (EG-605) takes it before it checks which of
     * the brand's events are still on offer, so of two requests adding one
     * event to two campaigns the second waits here for the first to commit,
     * then sees the event taken and refuses. Without it both find the event
     * free, and `uq_sponsor_campaign_events_tournament` decides instead: the
     * second dies on the violation, a 500 rather than a refusal the client
     * understands, and a caught violation would still fail the commit.
     *
     * Locked first and read after, as the lobby's row lock does (EG-507): a
     * `@Lock` query hands back the instance the persistence context already
     * holds, as it was before the wait.
     */
    fun findByIdForUpdate(id: Long): Sponsor?
}

class SponsorRowLockImpl(
    @PersistenceContext private val entityManager: EntityManager,
) : SponsorRowLock {
    override fun findByIdForUpdate(id: Long): Sponsor? =
        entityManager.find(Sponsor::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }
}
