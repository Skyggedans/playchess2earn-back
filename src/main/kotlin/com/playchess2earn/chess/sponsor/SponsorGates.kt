package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.springframework.stereotype.Component

/**
 * Compliance gate 2, the event class (EG-602): what a youth event may take.
 *
 * A youth event is for junior players, so two things are kept off it: a brand
 * whose category is not carried for all ages, and a money mission. The second
 * holds from both sides of a campaign. A campaign that pays a CASH mission
 * takes no youth event, and a campaign that holds a youth event sells no CASH
 * mission. The launch asks once more ([youthMoneyClash]) as a backstop for a
 * draft that came by both some other way.
 *
 * **One place for the rule.** Every path that can bring the two together asks
 * here: creating a tournament ([SponsorTournamentAdapter]), buying a mission
 * ([MissionService]) and launching ([SponsorCampaignService]). Attaching an
 * existing event to a campaign (EG-605) is to ask here too, through
 * [eventRefusals]. A second copy of "is this a money mission" anywhere else
 * would be the copy that drifts.
 *
 * The category is checked on its own, not through [Sponsor.canSpend]. A
 * RESTRICTED brand that a human has verified may spend, but verifying by hand
 * is a call about adults. A youth event takes only a brand we carry for
 * everyone.
 *
 * It reads campaign rows, and asks `tournament` which events are for juniors
 * through its root-package query service. Nothing it depends on reaches back
 * here, so the context has no cycle to refuse.
 */
@Component
class SponsorGates(
    private val missionRepository: SponsorMissionRepository,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val tournamentQueryService: TournamentQueryService,
) {
    /**
     * Why [sponsor] may not put its name on a youth event booked against
     * [campaignId] (null when there is no campaign), or null when it may.
     *
     * The category is told first. Removing a mission cannot fix it.
     */
    fun youthRefusal(
        sponsor: Sponsor,
        campaignId: Long?,
    ): SponsorGateRefusal? =
        when {
            sponsor.category.policy != SponsorCategoryPolicy.ALLOWED -> SponsorGateRefusal.YOUTH_CATEGORY
            campaignId != null && paysMoneyMissions(campaignId) -> SponsorGateRefusal.YOUTH_MONEY_MISSION
            else -> null
        }

    /**
     * [youthRefusal] for each of a set of candidate [events] that would be
     * refused, keyed by tournament id. An event that is not for juniors is
     * never refused. The campaign's missions are read once for the whole set,
     * not once per event, so this serves a list of candidates as well as one.
     */
    fun eventRefusals(
        sponsor: Sponsor,
        campaignId: Long?,
        events: Collection<SponsorTournamentRow>,
    ): Map<String, SponsorGateRefusal> {
        val youth = events.filter { it.youth }

        if (youth.isEmpty()) return emptyMap()

        val refusal = youthRefusal(sponsor, campaignId) ?: return emptyMap()

        return youth.associate { it.id to refusal }
    }

    /** Why a CASH mission may not be bought for [campaignId], or null when it may. */
    fun cashMissionRefusal(campaignId: Long): SponsorGateRefusal? =
        SponsorGateRefusal.YOUTH_MONEY_MISSION.takeIf { holdsYouthEvent(campaignId) }

    /** Whether [campaignId] holds a youth event and a CASH mission at once. */
    fun youthMoneyClash(campaignId: Long): Boolean = paysMoneyMissions(campaignId) && holdsYouthEvent(campaignId)

    /** Whether any event attached to [campaignId] is for juniors. */
    fun holdsYouthEvent(campaignId: Long): Boolean =
        tournamentQueryService.anyYouth(campaignEventRepository.findAllByCampaignId(campaignId).map { it.tournamentId })

    /**
     * Whether [campaignId] has a mission that pays money. A code mission does
     * not: it hands out the brand's own codes and never touches escrow.
     */
    private fun paysMoneyMissions(campaignId: Long): Boolean =
        missionRepository.findAllByCampaignIdOrderByIdAsc(campaignId).any { it.rewardType == MissionRewardType.CASH }
}

/**
 * Why gate 2 refused, under the names the wire already uses. The tournament
 * create path maps each one to a `SponsorFundingRefusal` of the same name, and
 * the event picker sends them as an event's `blockedReason`.
 */
enum class SponsorGateRefusal {
    /** A youth event, and the brand's category is not carried for all ages. */
    YOUTH_CATEGORY,

    /** A youth event and a money mission in one campaign. */
    YOUTH_MONEY_MISSION,
}
