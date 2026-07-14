package com.playchess2earn.chess.reputation

import org.springframework.data.jpa.repository.JpaRepository


interface ReputationEventRepository : JpaRepository<ReputationEvent, Long> {
    fun findAllByUserIdOrderByCreatedAtDesc(userId: Long): List<ReputationEvent>
}
