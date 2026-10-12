package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorCampaignRepository : JpaRepository<SponsorCampaign, Long> {
    /** A brand's campaigns, the one created last first — by time, never by id (EG-513). */
    fun findAllBySponsorIdOrderByCreatedAtDescIdDesc(sponsorId: Long): List<SponsorCampaign>
}
