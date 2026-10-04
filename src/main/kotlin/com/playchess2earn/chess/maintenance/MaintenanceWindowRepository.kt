package com.playchess2earn.chess.maintenance

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant


interface MaintenanceWindowRepository : JpaRepository<MaintenanceWindow, Long> {
    /** The window still in force, if any. At most one is ever open. */
    fun findFirstByEndedAtIsNullOrderByStartedAtDesc(): MaintenanceWindow?

    /**
     * Whether any window overlaps [from]..[to].
     *
     * An open window (`endedAt is null`) counts as reaching the present, so an
     * outage that is still going still excuses a game that went stale inside it.
     */
    @Query(
        """
        select count(w) > 0 from MaintenanceWindow w
        where w.startedAt <= :to
          and (w.endedAt is null or w.endedAt >= :from)
        """,
    )
    fun existsOverlapping(
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): Boolean

    /** The windows that overlap [from]..[to], oldest first; an open one reaches the present. */
    @Query(
        """
        select w from MaintenanceWindow w
        where w.startedAt <= :to
          and (w.endedAt is null or w.endedAt >= :from)
        order by w.startedAt
        """,
    )
    fun findOverlapping(
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): List<MaintenanceWindow>
}
