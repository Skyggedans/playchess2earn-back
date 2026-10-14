package com.playchess2earn.chess.money

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.util.Date

interface FairPlayRefundRepository : JpaRepository<FairPlayRefund, Long> {
    fun existsByCaseId(caseId: Long): Boolean

    /** The refund a case's verdict paid, or null when it paid none. At most one: `uq_fairplay_refunds_case`. */
    fun findByCaseId(caseId: Long): FairPlayRefund?

    /**
     * Stamps [caseId]'s refund as having given its clawback back, once: 1 when
     * this call stamped it, 0 when it was stamped already or clawed back
     * nothing. The database decides, so two overturns of one verdict could
     * never both return the money.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update FairPlayRefund r
           set r.clawbackReturnedAt = :at
         where r.caseId = :caseId
           and r.clawbackReturnedAt is null
           and r.clawedBackAmount > 0
        """,
    )
    fun markClawbackReturned(
        caseId: Long,
        at: Date,
    ): Int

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
