package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorAuditEventRepository : JpaRepository<SponsorAuditEvent, Long> {
    fun findTop100BySponsorIdOrderByIdDesc(sponsorId: Long): List<SponsorAuditEvent>
}
