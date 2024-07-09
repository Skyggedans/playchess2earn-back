package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.Complaint
import org.springframework.data.repository.CrudRepository

interface ComplaintRepository : CrudRepository<Complaint, Long> {
    fun findAllByGameIdAndActiveTrue(gameId: String): List<Complaint>
}