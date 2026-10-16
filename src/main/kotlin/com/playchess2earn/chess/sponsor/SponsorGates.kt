package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.springframework.stereotype.Component

/**
 * Compliance gate 2, the event class (EG-602): what a youth event may take.
 *
 * TODO(EG-602): every answer here is "allowed" until the feature commit.
 */
@Component
class SponsorGates(
    private val missionRepository: SponsorMissionRepository,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val tournamentQueryService: TournamentQueryService,
) {
    fun youthRefusal(
        sponsor: Sponsor,
        campaignId: Long?,
    ): SponsorGateRefusal? = null

    fun eventRefusals(
        sponsor: Sponsor,
        campaignId: Long?,
        events: Collection<SponsorTournamentRow>,
    ): Map<String, SponsorGateRefusal> = emptyMap()

    fun cashMissionRefusal(campaignId: Long): SponsorGateRefusal? = null

    fun youthMoneyClash(campaignId: Long): Boolean = false

    fun holdsYouthEvent(campaignId: Long): Boolean = false
}

/** Why gate 2 refused. */
enum class SponsorGateRefusal {
    YOUTH_CATEGORY,
    YOUTH_MONEY_MISSION,
}
