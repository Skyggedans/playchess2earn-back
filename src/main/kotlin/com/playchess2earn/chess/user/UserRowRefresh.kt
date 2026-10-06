package com.playchess2earn.chess.user

import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext

/**
 * A users row read again — the half of [UserRepository] a query method cannot
 * express.
 */
interface UserRowRefresh {
    /**
     * [user]'s row as the database holds it now, in the instance this
     * transaction manages: [user] itself when the persistence context holds
     * it, otherwise the one it holds or loads for that id.
     *
     * For after a write that went around the persistence context, or a lock
     * taken by a native query. A repository read hands back the managed
     * instance as it was first loaded, so a lobby seat read at the start of a
     * game ending would still carry the headline from before the settlement —
     * in the frame, in games_cache, and in any copy of it merged back later,
     * which writes every column of the row (EG-508).
     */
    fun refreshed(user: User): User
}

class UserRowRefreshImpl(
    @PersistenceContext private val entityManager: EntityManager,
) : UserRowRefresh {
    override fun refreshed(user: User): User {
        val managed =
            if (entityManager.contains(user)) {
                user
            } else {
                requireNotNull(entityManager.find(User::class.java, user.id)) { "No user with id ${user.id}" }
            }

        entityManager.refresh(managed)

        return managed
    }
}
