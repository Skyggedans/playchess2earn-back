package com.playchess2earn.chess.money

import org.springframework.data.jpa.repository.JpaRepository

interface FairPlayRefundRepository : JpaRepository<FairPlayRefund, Long> {
    fun existsByCaseId(caseId: Long): Boolean

    /**
     * The refunds a player received on a page of their games.
     *
     * Batched by design: the game-history endpoint renders a page at a time, and
     * asking per row would put a query inside the loop for a field that is null
     * for essentially every game ever played.
     */
    fun findAllByGameIdInAndVictimId(
        gameIds: Collection<String>,
        victimId: Long,
    ): List<FairPlayRefund>
}
