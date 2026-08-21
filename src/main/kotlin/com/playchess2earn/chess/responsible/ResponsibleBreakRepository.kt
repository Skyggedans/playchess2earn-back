package com.playchess2earn.chess.responsible

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.Date


interface ResponsibleBreakRepository : JpaRepository<ResponsibleBreak, Long> {
    fun findAllByUserIdOrderByStartedAtDesc(userId: Long): List<ResponsibleBreak>

    /**
     * Timeouts that have run out and not yet been announced. Self-exclusions are
     * excluded by construction: they never end on their own, so there is nothing
     * to announce.
     */
    @Query(
        """
        select b.id from ResponsibleBreak b
        where b.kind = com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind.TIMEOUT
          and b.endedNotifiedAt is null and b.endsAt <= :now
        """,
    )
    fun findEndedTimeoutIds(@Param("now") now: Date): List<Long>
}
