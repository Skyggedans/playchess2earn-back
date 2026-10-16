package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.sponsor.dto.SponsorAvailableEventDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignDto
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.springframework.stereotype.Service
import java.time.Clock

/** Stub for the RED tests of EG-605; implemented in the feat commit. */
@Service
class SponsorCampaignEventService(
    private val guard: SponsorGuard,
    private val sponsorRepository: SponsorRepository,
    private val campaignRepository: SponsorCampaignRepository,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val missionRepository: SponsorMissionRepository,
    private val auditRepository: SponsorAuditEventRepository,
    private val gates: SponsorGates,
    private val mapper: SponsorMapper,
    private val tournamentQueryService: TournamentQueryService,
    private val campaignService: SponsorCampaignService,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun available(
        slug: String,
        userId: Long,
        campaignId: Long,
    ): List<SponsorAvailableEventDto> = TODO("EG-605")

    fun attach(
        slug: String,
        userId: Long,
        campaignId: Long,
        tournamentIds: List<String>,
    ): SponsorCampaignDto = TODO("EG-605")

    fun detach(
        slug: String,
        userId: Long,
        campaignId: Long,
        tournamentId: String,
    ): SponsorCampaignDto = TODO("EG-605")
}
