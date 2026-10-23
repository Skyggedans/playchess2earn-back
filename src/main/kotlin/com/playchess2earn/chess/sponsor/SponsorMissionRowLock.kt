package com.playchess2earn.chess.sponsor

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.persistence.PersistenceContext

/**
 * A mission read under its row lock — the half of [SponsorMissionRepository] a
 * derived or `@Query` method cannot express.
 */
interface SponsorMissionRowLock {
    /**
     * The mission with its row locked until the transaction ends, holding what
     * the database holds once the lock is granted; null when there is no such
     * mission.
     *
     * The order every writer of a mission and the claims on it takes them in
     * (EG-624): **the mission first, then the claim rows.** A player's
     * [MissionService.claim] used to mark its own claim row paid and spend from
     * the mission afterwards, while [MissionService.close] ended the mission
     * and expired its claims afterwards. Crossing, the two made a cycle
     * Postgres broke by aborting one of them — usually the player's claim,
     * which reached them as a 500 and had to be collected again. This is taken
     * for the latch, not for what it reads back: the money itself still moves
     * through [SponsorMissionRepository.pay], a conditional update on the row
     * as it stands.
     *
     * Locked first and read after, as the lobby's row lock does (EG-507): a
     * `@Lock` query hands back the instance the persistence context already
     * holds, as it was before the wait.
     */
    fun findByIdForUpdate(id: Long): SponsorMission?
}

class SponsorMissionRowLockImpl(
    @PersistenceContext private val entityManager: EntityManager,
) : SponsorMissionRowLock {
    override fun findByIdForUpdate(id: Long): SponsorMission? =
        entityManager.find(SponsorMission::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }
}
