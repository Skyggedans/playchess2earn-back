package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface SponsorCampaignEventRepository : JpaRepository<SponsorCampaignEvent, Long> {
    fun findAllByCampaignId(campaignId: Long): List<SponsorCampaignEvent>

    fun findByTournamentId(tournamentId: String): SponsorCampaignEvent?

    /** Every event attached to any of a brand's campaigns: which campaign a statement's event row belongs to. */
    fun findAllByCampaignSponsorId(sponsorId: Long): List<SponsorCampaignEvent>

    /**
     * Which of [ids] some campaign already holds, in one query: what the
     * campaign builder leaves off its list of events to add (EG-605).
     */
    @Query("select e.tournamentId from SponsorCampaignEvent e where e.tournamentId in :ids")
    fun attachedTournamentIds(
        @Param("ids") ids: Collection<String>,
    ): List<String>
}
