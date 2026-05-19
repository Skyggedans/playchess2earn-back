package com.playchess2earn.chess.complaint

import org.springframework.data.jpa.repository.JpaRepository


interface ComplaintRepository : JpaRepository<Complaint, Long> {
    fun findAllByGameIdAndActiveTrue(gameId: String): List<Complaint>
}