package com.playchess2earn.chess.session

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID


interface AuthSessionRepository : JpaRepository<AuthSession, UUID> {
    fun findByUserIdAndRevokedFalseOrderByLastActiveAtDesc(userId: Long): List<AuthSession>

    /** Ownership-scoped lookup — the revoke path only ever loads through this. */
    fun findByIdAndUserId(id: UUID, userId: Long): AuthSession?
}
