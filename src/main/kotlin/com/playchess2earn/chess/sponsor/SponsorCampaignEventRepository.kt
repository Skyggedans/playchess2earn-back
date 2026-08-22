package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorCampaignEventRepository : JpaRepository<SponsorCampaignEvent, Long> {
    fun findAllByCampaignId(campaignId: Long): List<SponsorCampaignEvent>

    fun findByTournamentId(tournamentId: String): SponsorCampaignEvent?
}
