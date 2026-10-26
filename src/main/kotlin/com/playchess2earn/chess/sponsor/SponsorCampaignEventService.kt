package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.sponsor.dto.SponsorAvailableEventDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignDto
import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.Date

/**
 * The events a brand picks for a campaign itself (EG-605): the list of its
 * upcoming events it may add, adding them, and taking one out of a draft.
 *
 * ### Two ways into a campaign
 *
 * An event created against a live campaign joins it as it is created, with a
 * boost the campaign escrows for it ([SponsorCampaignService.attachEvent]).
 * This is the other way in: an event the brand already made, picked from a
 * list and added at **no boost**. Nothing is escrowed and `committed_boost`
 * does not move. Whatever prize money the event has stays where it was put
 * when the event was created, and settles as it always did; the campaign books
 * none of it ([SponsorSettlementListener]). The row is there so the campaign
 * reports on the event and may sell missions for it, which an event-scoped
 * mission needs (EG-603), and so a draft can hold events at all.
 *
 * ### What is on offer
 *
 * The brand's own scheduled events, whatever their visibility, that no
 * campaign holds yet. Another organiser's tournament is never offered: the
 * tournament module reads them by the brand, and adding re-reads that same
 * list rather than trusting the ids the client sends.
 *
 * ### Why adding locks the brand's row
 *
 * Two people on a team adding one event to two campaigns at once would both
 * find it free, and `uq_sponsor_campaign_events_tournament` would decide: the
 * second request dies on the violation, a 500 rather than an answer, and a
 * caught violation would still fail its commit. Locked first, the second
 * request waits for the first, finds the event taken and refuses with the
 * 409 that tells the client to reload its list.
 */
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
    /**
     * The brand's events [campaignId] could take, the soonest first, each with
     * the reason it cannot when there is one.
     *
     * A campaign that takes no more events blocks every row with
     * `CAMPAIGN_CLOSED`, over anything else: nothing about one event can
     * change that. An event that starts after the term comes next, over a
     * gate: the campaign cannot hold that event at all, whatever its category
     * (EG-627). Otherwise gate 2 answers per youth event, the category before
     * the money mission.
     */
    @Transactional(readOnly = true)
    fun available(
        slug: String,
        userId: Long,
        campaignId: Long,
    ): List<SponsorAvailableEventDto> {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)
        // This brand's campaign before the gates are asked anything: they read
        // its missions, and nobody may learn whether another brand's campaign
        // pays money.
        val campaign = requireCampaign(access.sponsor.id!!, campaignId)
        val rows = onOffer(access.sponsor.id!!)
        val blocked =
            if (takesNewEvents(campaign)) {
                gates.eventRefusals(access.sponsor, campaignId, rows).mapValues { it.value.name } +
                    rows.filterNot { startsInsideTerm(campaign, it) }.associate { it.id to EVENT_AFTER_TERM }
            } else {
                rows.associate { it.id to CAMPAIGN_CLOSED }
            }

        return rows.map { SponsorAvailableEventDto(tournament = mapper.toRowDto(it), blockedReason = blocked[it.id]) }
    }

    /**
     * Adds [tournamentIds] to a draft, or to a live campaign that still takes
     * events, at no boost: all of them, or none when any one cannot join.
     * SPEND, like editing the campaign.
     */
    @Transactional
    fun attach(
        slug: String,
        userId: Long,
        campaignId: Long,
        tournamentIds: List<String>,
    ): SponsorCampaignDto {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)
        val sponsorId = access.sponsor.id!!

        // Before anything is read: what is on offer is decided by whoever
        // holds this row (see the class note).
        val sponsor =
            sponsorRepository.findByIdForUpdate(sponsorId)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such brand")
        val campaign = requireCampaign(sponsorId, campaignId)

        if (!takesNewEvents(campaign)) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.SPONSOR_CAMPAIGN_NOT_LIVE,
                "This campaign takes no more events",
            )
        }

        val offered = onOffer(sponsorId).associateBy { it.id }
        val picked =
            tournamentIds.distinct().map { id ->
                offered[id]
                    ?: throw CodedApiException(
                        HttpStatus.CONFLICT,
                        ApiErrorCode.SPONSOR_EVENT_NOT_AVAILABLE,
                        "That event can no longer be added",
                    )
            }

        // The term covers the days the brand bought, and the campaign waits
        // for every event it holds: one starting after the term would stretch
        // it to that event (EG-627). Told before a gate, as the list dims it
        // before a gate too.
        picked.firstOrNull { !startsInsideTerm(campaign, it) }?.let {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.SPONSOR_EVENT_AFTER_TERM,
                "That event starts after this campaign's term ends",
            )
        }

        // Gate 2, as every other path that brings a youth event and a money
        // mission together asks it. One refusal is the same for every youth
        // event here: it depends on the brand and the campaign, not the event.
        gates
            .eventRefusals(sponsor, campaignId, picked)
            .values
            .firstOrNull()
            ?.let { throw refuse(it) }

        picked.forEach { row ->
            // No boost, and nothing escrowed: see the class note.
            campaignEventRepository.save(SponsorCampaignEvent(campaign = campaign, tournamentId = row.id))
            audit(sponsorId, userId, SponsorAuditEvent.CAMPAIGN_EVENT_ADDED, "${row.id} to ${campaign.name} (${campaign.id})")
        }

        return campaignService.get(slug, userId, campaignId)
    }

    /**
     * Takes [tournamentId] out of a draft. A launched campaign keeps its
     * events: its missions are live and its report is running.
     *
     * Refused while a mission of the campaign names the event: the mission
     * would be left pinned to an event its campaign no longer holds, which is
     * the state EG-603 closed.
     */
    @Transactional
    fun detach(
        slug: String,
        userId: Long,
        campaignId: Long,
        tournamentId: String,
    ): SponsorCampaignDto {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)

        // As adding does, and as buying a mission does: a mission bought for
        // this event at the same moment is either seen below or refused.
        val _ = sponsorRepository.findByIdForUpdate(access.sponsor.id!!)
        val campaign = requireCampaign(access.sponsor.id!!, campaignId)
        val attached =
            campaignEventRepository.findByTournamentId(tournamentId)?.takeIf { it.campaign.id == campaignId }
                ?: throw ApiException(HttpStatus.NOT_FOUND, "That event is not in this campaign")

        if (!campaign.status.isEditable) {
            throw ApiException(HttpStatus.CONFLICT, "A launched campaign keeps its events")
        }

        if (missionRepository.existsByCampaignIdAndTournamentId(campaignId, tournamentId)) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.SPONSOR_EVENT_HAS_MISSIONS,
                "Remove this event's missions first",
            )
        }

        campaignEventRepository.delete(attached)
        audit(access.sponsor.id!!, userId, SponsorAuditEvent.CAMPAIGN_EVENT_REMOVED, "$tournamentId from ${campaign.name} (${campaign.id})")

        return campaignService.get(slug, userId, campaignId)
    }

    /** The brand's scheduled events that no campaign holds yet, the soonest first. */
    private fun onOffer(sponsorId: Long): List<SponsorTournamentRow> {
        val rows = tournamentQueryService.scheduledRowsForSponsor(sponsorId)

        if (rows.isEmpty()) return rows

        val held = campaignEventRepository.attachedTournamentIds(rows.map { it.id }).toSet()

        return rows.filterNot { held.contains(it.id) }
    }

    /**
     * Whether [campaign] may take another event: a draft always, a live one
     * inside its term ([SponsorCampaign.takesEvents]), a closed one never.
     */
    private fun takesNewEvents(campaign: SponsorCampaign): Boolean =
        campaign.status == SponsorCampaignStatus.DRAFT || campaign.takesEvents(Date.from(clock.instant()))

    /** Whether [row] begins inside [campaign]'s term, the create path's own question (EG-627). */
    private fun startsInsideTerm(
        campaign: SponsorCampaign,
        row: SponsorTournamentRow,
    ): Boolean = campaign.startsInsideTerm(Date.from(row.startsAt))

    /** Gate 2's refusal as the add path answers it, under the codes the tournament create path uses. */
    private fun refuse(refusal: SponsorGateRefusal): ApiException =
        when (refusal) {
            SponsorGateRefusal.YOUTH_CATEGORY -> {
                CodedApiException(
                    HttpStatus.FORBIDDEN,
                    ApiErrorCode.SPONSOR_YOUTH_CATEGORY,
                    "That brand cannot sponsor a youth event: its category is not carried for all ages",
                )
            }

            SponsorGateRefusal.YOUTH_MONEY_MISSION -> {
                CodedApiException(
                    HttpStatus.CONFLICT,
                    ApiErrorCode.SPONSOR_YOUTH_MONEY_MISSION,
                    "That campaign pays money missions, so it cannot take a youth event",
                )
            }
        }

    /** Another brand's campaign is a 404, as everywhere else: the id space is no oracle. */
    private fun requireCampaign(
        sponsorId: Long,
        campaignId: Long,
    ): SponsorCampaign =
        campaignRepository.findById(campaignId).orElse(null)?.takeIf { it.sponsor.id == sponsorId }
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")

    private fun audit(
        sponsorId: Long,
        actorUserId: Long,
        action: String,
        detail: String,
    ) {
        auditRepository.save(
            SponsorAuditEvent(
                sponsorId = sponsorId,
                actorUserId = actorUserId,
                action = action,
                detail = detail,
            ),
        )
    }

    private companion object {
        /** The `blockedReason` of every row of a campaign that takes no more events. */
        const val CAMPAIGN_CLOSED = "CAMPAIGN_CLOSED"

        /** The `blockedReason` of a row that starts after the campaign's term ends (EG-627). */
        const val EVENT_AFTER_TERM = "EVENT_AFTER_TERM"
    }
}
