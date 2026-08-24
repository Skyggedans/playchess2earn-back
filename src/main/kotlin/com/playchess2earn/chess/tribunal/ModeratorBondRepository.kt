package com.playchess2earn.chess.tribunal

import org.springframework.data.jpa.repository.JpaRepository

interface ModeratorBondRepository : JpaRepository<ModeratorBond, Long> {
    fun findByUserId(userId: Long): ModeratorBond?
}
