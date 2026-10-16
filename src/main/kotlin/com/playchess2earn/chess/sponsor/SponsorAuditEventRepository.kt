package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.Date

interface SponsorAuditEventRepository : JpaRepository<SponsorAuditEvent, Long> {
    /** A brand's latest hundred events, newest first — by time, never by id (EG-513). */
    fun findTop100BySponsorIdOrderByCreatedAtDescIdDesc(sponsorId: Long): List<SponsorAuditEvent>

    /**
     * When each of these brands last put its application in: one row per brand
     * that ever has, none for one that never did. One query for the whole admin
     * queue.
     */
    @Query(
        """
        select new com.playchess2earn.chess.sponsor.SponsorSubmission(a.sponsorId, max(a.createdAt))
          from SponsorAuditEvent a
         where a.action = :action and a.sponsorId in :sponsorIds
         group by a.sponsorId
        """,
    )
    fun latestByAction(
        @Param("sponsorIds") sponsorIds: Collection<Long>,
        @Param("action") action: String,
    ): List<SponsorSubmission>
}

/** A brand and the time of its latest audit row of one kind. */
data class SponsorSubmission(val sponsorId: Long, val at: Date?)
