package com.playchess2earn.chess.lobby

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.persistence.PersistenceContext

/**
 * The lobby row, read under a lock — the half of [LobbyRepository] a derived
 * or `@Query` method cannot express.
 */
interface LobbyRowLock {
    /**
     * The board with its row locked until the transaction ends, holding what
     * the database holds once the lock is granted; null when there is no such
     * board.
     *
     * Every request that changes a waiting board reads it through this before
     * any money moves, so the second of two such requests waits here for the
     * first to commit and then sees what it wrote. Read without the lock, two
     * accepts both found WAIT, both escrowed and both got a 200, and the game
     * and the lobby seated different players (EG-507).
     *
     * The lock is taken first and the row read after it, because both
     * one-statement forms hand back what the row held before the wait. A `@Lock` query locks the row but returns the instance the
     * persistence context already holds, unrefreshed — and two callers come
     * with one: `NotificationService.accept` reads the board through the
     * invite (`Notification.lobbyGame` is EAGER), `LobbyService.cancelAllChallenges`
     * through its list. A locked `find` or `refresh` reads first: the board's
     * players are EAGER outer joins, which Postgres will not lock, so
     * Hibernate reads the row and only then follows with
     * `select id from lobby where id=? for update`.
     */
    fun findByIdForUpdate(id: String): LobbyGame?
}

class LobbyRowLockImpl(
    @PersistenceContext private val entityManager: EntityManager,
) : LobbyRowLock {
    override fun findByIdForUpdate(id: String): LobbyGame? =
        entityManager.find(LobbyGame::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }
}
