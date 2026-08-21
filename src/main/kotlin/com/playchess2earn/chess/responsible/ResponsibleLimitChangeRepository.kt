package com.playchess2earn.chess.responsible

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.Date


interface ResponsibleLimitChangeRepository : JpaRepository<ResponsibleLimitChange, Long> {
    /**
     * Every raise a player is still waiting on — at most one per field, which
     * `uq_responsible_limit_changes_pending` guarantees.
     */
    @Query(
        """
        select c from ResponsibleLimitChange c
        where c.userId = :userId and c.appliedAt is null and c.cancelledAt is null
        """,
    )
    fun findPendingByUserId(@Param("userId") userId: Long): List<ResponsibleLimitChange>

    fun findFirstByUserIdAndFieldAndAppliedAtIsNullAndCancelledAtIsNull(
        userId: Long,
        field: ResponsibleLimitField,
    ): ResponsibleLimitChange?

    /**
     * Raises whose 24 hours have run out but whose row has not been tidied yet.
     * Ids only: the schedule opens a transaction per row, so loading entities
     * here would detach them.
     */
    @Query(
        """
        select c.id from ResponsibleLimitChange c
        where c.appliedAt is null and c.cancelledAt is null and c.effectiveAt <= :now
        """,
    )
    fun findDueIds(@Param("now") now: Date): List<Long>
}
