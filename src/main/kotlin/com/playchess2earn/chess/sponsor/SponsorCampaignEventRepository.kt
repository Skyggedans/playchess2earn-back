package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface SponsorCampaignEventRepository : JpaRepository<SponsorCampaignEvent, Long> {
    fun findAllByCampaignId(campaignId: Long): List<SponsorCampaignEvent>

    /**
     * Just the events a campaign holds, by id (EG-629).
     *
     * What the youth gate asks is whether any of them is a junior event, and
     * it asks the tournament module by id — the rows themselves, with their
     * boosts and escrow stamps, were loaded and thrown away.
     */
    @Query("select e.tournamentId from SponsorCampaignEvent e where e.campaign.id = :campaignId")
    fun findTournamentIdsByCampaignId(
        @Param("campaignId") campaignId: Long,
    ): List<String>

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
