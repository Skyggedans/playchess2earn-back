package com.playchess2earn.chess.money

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.math.BigDecimal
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
     * Records what a verdict's fine actually took for the panel (EG-667).
     *
     * Unconditional, and it does not need to be more: the fine rides inside the
     * verdict's own transaction, immediately after the row whose UNIQUE
     * `case_id` is what makes a verdict impossible to pay out twice — and
     * EG-531 serialises resolution on a row lock above that. The stamp its
     * return needs is the conditional one, [markFineReturned].
     */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update FairPlayRefund r
           set r.fineCollectedAmount = :amount
         where r.caseId = :caseId
        """,
    )
    fun recordFineCollected(
        caseId: Long,
        amount: BigDecimal,
    )

    /**
     * Stamps [caseId]'s refund as having given its fine back, once: 1 when this
     * call stamped it, 0 when it was stamped already or the fine took nothing.
     * The database decides, so two overturns of one verdict could never both
     * return it.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update FairPlayRefund r
           set r.fineReturnedAt = :at
         where r.caseId = :caseId
           and r.fineReturnedAt is null
           and r.fineCollectedAmount > 0
        """,
    )
    fun markFineReturned(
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
