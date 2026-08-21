package com.playchess2earn.chess.responsible

import org.springframework.data.jpa.repository.JpaRepository


interface ResponsibleLimitsRepository : JpaRepository<ResponsibleLimits, Long> {
    fun findByUserId(userId: Long): ResponsibleLimits?
}
