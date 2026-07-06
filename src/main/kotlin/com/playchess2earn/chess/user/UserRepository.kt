package com.playchess2earn.chess.user

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor


interface UserRepository : JpaRepository<User, Long>, JpaSpecificationExecutor<User> {
    fun findByEmail(email: String): User?
    fun findByNickname(nickname: String): User?

    /** Active players — the leaderboard "players total". */
    fun countByEnabledTrue(): Long
}