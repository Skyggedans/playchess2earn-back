package com.playchess2earn.chess.user

import java.util.Date


/** A user's standing account lock, as the modules that must react to one see it. */
data class AccountLockSnapshot(
    val reason: String,
    val caseId: Long?,
    val lockedAt: Date,
    /** Null = permanent — liftable only by a successful appeal. */
    val lockedUntil: Date?,
    /** What the lock leaves the player; FREEZE, as every lock before V156, when unsaid. */
    val kind: AccountLockKind = AccountLockKind.FREEZE,
)

/**
 * Supplies a user's standing account lock. Locks live in the `reputation`
 * module; this port lets the foundational `user` module (for the `/user/@me`
 * payload) and `lobby` (for its gameplay guard) read one without depending on
 * `reputation` — the implementing adapter lives in `reputation`, which already
 * depends on `user`, so the edge points the right way and no module cycle forms.
 *
 * Declared here rather than in `lobby` because `user` serves both consumers for
 * free; declaring it in `lobby` would force a new `reputation -> lobby` edge.
 *
 * Mirrors [UserGameStatsProvider] and [UserChallengePolicyProvider].
 */
interface AccountLockProvider {
    fun lockFor(userId: Long): AccountLockSnapshot?
}
