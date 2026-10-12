package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorAuditEventRepository : JpaRepository<SponsorAuditEvent, Long> {
    /** A brand's latest hundred events, newest first — by time, never by id (EG-513). */
    fun findTop100BySponsorIdOrderByCreatedAtDescIdDesc(sponsorId: Long): List<SponsorAuditEvent>
}
