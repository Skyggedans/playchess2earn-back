package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.AccountLockSnapshot
import org.springframework.stereotype.Component


/**
 * Exposes a user's standing lock to the `user` and `lobby` modules, implementing
 * the `user` module's [AccountLockProvider] so neither need depend on
 * `reputation`. Mirrors [ReputationAdapter].
 */
@Component
class AccountLockAdapter(
    private val accountLockService: AccountLockService,
) : AccountLockProvider {
    override fun lockFor(userId: Long): AccountLockSnapshot? {
        val lock = accountLockService.activeLock(userId) ?: return null

        return AccountLockSnapshot(
            reason = lock.reason,
            caseId = lock.caseId,
            lockedAt = lock.lockedAt,
            lockedUntil = lock.lockedUntil,
            kind = lock.kind,
        )
    }
}
