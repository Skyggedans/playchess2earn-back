package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorCampaignEventRepository : JpaRepository<SponsorCampaignEvent, Long> {
    fun findAllByCampaignId(campaignId: Long): List<SponsorCampaignEvent>

    fun findByTournamentId(tournamentId: String): SponsorCampaignEvent?

    /** Every event attached to any of a brand's campaigns: which campaign a statement's event row belongs to. */
    fun findAllByCampaignSponsorId(sponsorId: Long): List<SponsorCampaignEvent>
}
