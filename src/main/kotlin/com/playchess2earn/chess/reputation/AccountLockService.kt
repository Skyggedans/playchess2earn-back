package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.AccountLockKind
import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date


/**
 * Write + read side of account locks. A lock is an explicit, persisted decision
 * — NOT `if (band == SUSPENDED)`: reputation starts at 80 and the harshest
 * single penalty is −40, so no verdict can ever reach the SUSPENDED floor of 30.
 *
 * The band is deliberately left alone. It is a label on the SCORE; a lock is a
 * separate sanction. Flooring the score to force `locked => SUSPENDED` would
 * leave an expired timed lock reading "Suspended" forever on an unlocked
 * account, and would silently exceed the published penalty table.
 */
@Service
class AccountLockService(
    private val accountLockRepository: AccountLockRepository,
    private val userRepository: UserRepository,
) {
    /**
     * Locks [userId] until [until] (null = permanent), as a [kind] lock.
     * Idempotent twice over: an account that already stands locked keeps its
     * existing lock, and `uq_account_locks_case` makes re-resolving one case a
     * no-op at the DB level. Returns the lock in force — new or pre-existing —
     * or null when [userId] does not resolve.
     *
     * The one exception to "the standing lock stays" is a BAN over a FREEZE: a
     * review that turns up fraud must be able to close the wallet, so the ban
     * is written beside the freeze and [activeLock] lets it govern (EG-782).
     *
     * Deliberately never throws: this runs inside `TribunalService.resolve`'s
     * transaction, so an exception would roll back the case status, the
     * reputation event and the verdict publish along with it.
     */
    @IgnorableReturnValue
    @Transactional
    fun lock(
        userId: Long,
        reason: String,
        caseId: Long?,
        until: Date?,
        kind: AccountLockKind,
    ): AccountLock? {
        val standing = activeLock(userId)

        if (standing != null && (standing.kind == AccountLockKind.BAN || kind == AccountLockKind.FREEZE)) return standing

        if (caseId != null && accountLockRepository.existsByCaseId(caseId)) return null

        val user = userRepository.findById(userId).orElse(null) ?: return null

        return accountLockRepository.save(
            AccountLock(
                user = user,
                reason = reason,
                caseId = caseId,
                lockedAt = Date(),
                lockedUntil = until,
                kind = kind,
            ),
        )
    }

    /**
     * Lifts the lock [caseId] created, recording [reason]. Returns the lifted
     * row, or null when that case locked nothing — a NONE-lockPolicy verdict, or
     * a lock already lifted. Both are ordinary outcomes, not failures.
     *
     * Keyed by case, not by user: `uq_account_locks_case` guarantees at most one
     * row per case, and the caller (a won appeal) knows which case it overturned,
     * not which of the player's locks that case produced.
     *
     * Unlike [lock], this DOES propagate. [lock] swallows everything because a
     * sanction that fails must not cost the platform a verdict; lifting is the
     * mirror image — an overturn that records a win in the public archive while
     * the account stays locked is the worst outcome the appeal flow has, so a
     * failure here must roll the whole overturn back.
     */
    @IgnorableReturnValue
    @Transactional
    fun lift(caseId: Long, reason: String): AccountLock? {
        val standing = accountLockRepository.findByCaseIdAndLiftedAtIsNull(caseId) ?: return null

        return accountLockRepository.save(standing.copyLifted(liftedAt = Date(), liftReason = reason))
    }

    /**
     * [userId]'s lock in force, or null.
     *
     * Expiry is COMPUTED, never swept: no scheduler, no window in which a
     * run-out term still blocks, and no write on a read path. When more than one
     * unlifted lock is in force, a BAN governs over a FREEZE (a ban written over
     * a review, see [lock]); among locks of one kind (only reachable by a
     * concurrent double verdict) the one that ends LAST governs — a permanent
     * lock always wins.
     */
    fun activeLock(userId: Long): AccountLock? {
        val now = Date()

        return accountLockRepository
            .findAllByUserIdAndLiftedAtIsNull(userId)
            .filter { it.isInForce(now) }
            .maxWithOrNull(
                compareBy<AccountLock> { it.kind == AccountLockKind.BAN }
                    .thenBy { it.lockedUntil?.time ?: Long.MAX_VALUE },
            )
    }
}
