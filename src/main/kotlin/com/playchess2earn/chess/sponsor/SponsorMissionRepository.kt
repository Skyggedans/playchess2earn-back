package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorMissionRepository : JpaRepository<SponsorMission, Long> {
    fun findAllByCampaignIdOrderByIdAsc(campaignId: Long): List<SponsorMission>

    /**
     * Every mission an event-scoped signal could advance.
     *
     * Campaign-wide missions have a null `tournamentId` and are matched
     * separately, so a puzzle solved during no tournament at all still counts.
     */
    fun findAllByTournamentId(tournamentId: String): List<SponsorMission>

    fun findAllByTournamentIdAndStatus(
        tournamentId: String,
        status: SponsorMissionStatus,
    ): List<SponsorMission>

    fun findAllByTemplateAndStatus(
        template: MissionTemplate,
        status: SponsorMissionStatus,
    ): List<SponsorMission>
}
