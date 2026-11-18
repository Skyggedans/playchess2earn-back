package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

interface SponsorPlacementStatRepository : JpaRepository<SponsorPlacementStat, Long> {
    /**
     * Adds one to the day's count, opening the row when it is the first.
     *
     * Native and `ON CONFLICT … DO UPDATE` rather than read-then-save: two
     * viewers' beacons for the same placement on the same day race the insert,
     * and a caught unique violation would still fail the transaction (EG-622).
     */
    @IgnorableReturnValue
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
        insert into sponsor_placement_stats (sponsor_id, placement, kind, day, total, created_at, updated_at)
        values (:sponsorId, :placement, :kind, :day, 1, now(), now())
        on conflict (sponsor_id, placement, kind, day)
        do update set total = sponsor_placement_stats.total + 1, updated_at = now()
        """,
        nativeQuery = true,
    )
    fun increment(
        @Param("sponsorId") sponsorId: Long,
        @Param("placement") placement: String,
        @Param("kind") kind: String,
        @Param("day") day: LocalDate,
    ): Int

    /** Every beacon of [kind] the brand ever had, across placements and days. */
    @Query(
        """
        select coalesce(sum(s.total), 0) from SponsorPlacementStat s
        where s.sponsorId = :sponsorId and s.kind = :kind
        """,
    )
    fun totalOf(
        @Param("sponsorId") sponsorId: Long,
        @Param("kind") kind: SponsorBeaconKind,
    ): Long
}
