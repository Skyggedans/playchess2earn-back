package com.playchess2earn.chess.reputation

import org.springframework.data.jpa.repository.JpaRepository


interface ReputationEventRepository : JpaRepository<ReputationEvent, Long> {
    fun findAllByUserIdOrderByCreatedAtDesc(userId: Long): List<ReputationEvent>

    /**
     * The user's most recent penalty (negative delta), or null if they have
     * never been penalised. Backs the Clean Hands trophy's "days since", which
     * only needs the newest one — not the whole log.
     */
    fun findFirstByUserIdAndDeltaLessThanOrderByCreatedAtDesc(
        userId: Long,
        delta: Int,
    ): ReputationEvent?
}
