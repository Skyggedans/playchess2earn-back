package com.playchess2earn.chess.session

/**
 * Whether an account may hold a session (EG-540).
 *
 * Asked by [SessionService] before it mints or rotates one: a closed account
 * gets neither, whichever sign-in path asked. The `user` module answers --
 * `session` cannot depend on it, since `user` already depends on `session`.
 */
fun interface AccountStatusProvider {
    /** False for a closed (soft-deleted) account, and for one that does not exist. */
    fun isOpen(userId: Long): Boolean
}
