package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDate

interface SponsorVisitRepository : JpaRepository<SponsorVisit, Long> {
    fun countBySponsorIdAndKind(sponsorId: Long, kind: SponsorVisitKind): Long

    /** One row per day, for the chart. Days with nothing are simply absent. */
    @Query(
        """
        select v.day as day, count(v) as total from SponsorVisit v
        where v.sponsorId = :sponsorId and v.kind = :kind and v.day >= :from
        group by v.day order by v.day
        """,
    )
    fun dailyCounts(
        @Param("sponsorId") sponsorId: Long,
        @Param("kind") kind: SponsorVisitKind,
        @Param("from") from: LocalDate,
    ): List<SponsorVisitDayRow>
}

/** One day's count of one kind of visit. */
interface SponsorVisitDayRow {
    fun getDay(): LocalDate

    fun getTotal(): Long
}
