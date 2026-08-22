package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorCampaignRepository : JpaRepository<SponsorCampaign, Long> {
    fun findAllBySponsorIdOrderByIdDesc(sponsorId: Long): List<SponsorCampaign>
}
