package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.Complaint
import org.springframework.data.jpa.repository.JpaRepository

interface ComplaintRepository : JpaRepository<Complaint, Long> {
    fun findAllByGameIdAndActiveTrue(gameId: String): List<Complaint>
}