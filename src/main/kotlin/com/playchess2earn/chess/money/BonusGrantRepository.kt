package com.playchess2earn.chess.money

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.persistence.PersistenceContext
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

interface BonusGrantRepository :
    JpaRepository<BonusGrant, Long>,
    BonusGrantRowLock {
    fun findByReferenceTypeAndReferenceId(
        referenceType: String,
        referenceId: String,
    ): BonusGrant?

    fun existsByUserIdAndStatus(
        userId: Long,
        status: BonusGrantStatus,
    ): Boolean

    /** Oldest first: the order wagering works grants off in. */
    fun findAllByUserIdAndStatusOrderByCreatedAtAscIdAsc(
        userId: Long,
        status: BonusGrantStatus,
    ): List<BonusGrant>

    fun findAllByUserIdOrderByCreatedAtDescIdDesc(userId: Long): List<BonusGrant>

    /** Held grants past their expiry, oldest first: what the sweep voids. */
    fun findAllByStatusAndExpiresAtLessThanEqualOrderByCreatedAtAscIdAsc(
        status: BonusGrantStatus,
        expiresAt: Instant,
    ): List<BonusGrant>
}

/** A bonus grant read under its row lock. */
interface BonusGrantRowLock {
    /**
     * The grant with its row locked until the transaction ends, holding what
     * the database holds once the lock is granted.
     *
     * Two stakes settling at once for one player both add to the same grant;
     * read without the lock, both see the same [BonusGrant.wagered], and the
     * second write loses the first stake — or both see it cross the line and
     * the bonus is credited twice.
     */
    fun findByIdForUpdate(id: Long): BonusGrant?
}

class BonusGrantRowLockImpl(
    @PersistenceContext private val entityManager: EntityManager,
) : BonusGrantRowLock {
    override fun findByIdForUpdate(id: Long): BonusGrant? =
        entityManager.find(BonusGrant::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }
}
