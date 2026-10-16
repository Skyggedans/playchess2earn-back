package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.LedgerEntry
import com.playchess2earn.chess.money.LedgerLeg
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.SponsorStatementPageDto
import com.playchess2earn.chess.sponsor.dto.SponsorStatementRowDto
import com.playchess2earn.chess.tournament.SponsorLedgerLeg
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.RoundingMode

/**
 * A brand's money, as the ledger recorded it (EG-610): every movement of the
 * billing member's balance that a campaign or a funded event caused, newest
 * first, for the cabinet and as a CSV.
 *
 * ### Read from the ledger, not from the campaign columns
 *
 * The campaign row says what was promised and what it adds up to; only the
 * ledger says what actually moved, when, and from whose balance. A brand
 * reconciling its own books needs the second, and a statement built from the
 * first could never disagree with the screen it sits under — which is the
 * point of having one.
 *
 * ### Legs
 *
 * A campaign's money sits under `Sponsorship`/campaign id on the member who
 * funded it; an event's boost under `Tournament`/event id on the member who
 * funded that. Reserve and release rows are shared with everyone else under
 * the same reference — the player paid by a mission, the organizer's fund,
 * every entry — so each is read as a leg of (reference, payer) and never as a
 * reference alone. A draft never launched has no funder, and so no leg.
 *
 * ### One row, one line
 *
 * Every line is one ledger row with its own signed amount, mapped 1:1 to a
 * [SponsorStatementKind], so the statement sums to what the payer's balance
 * moved. The one place it cannot is an event where the payer also put their
 * own money (a `mixed` event): their release carries both, and a win of
 * theirs is not the brand's to list. Those lines say so rather than guess at a
 * split.
 */
@Service
@Transactional(readOnly = true)
class SponsorStatementService(
    private val guard: SponsorGuard,
    private val campaignRepository: SponsorCampaignRepository,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val tournamentQueryService: TournamentQueryService,
    private val moneyService: MoneyService,
) {
    /** One page of the statement: the whole brand, or one of its campaigns and the events attached to it. */
    fun statement(
        slug: String,
        userId: Long,
        campaignId: Long?,
        page: Int,
        size: Int,
    ): SponsorStatementPageDto {
        val scope = scope(guard.require(slug, userId, SponsorCapability.VIEW).sponsor, campaignId)
        val bounded = size.coerceIn(1, MAX_PAGE_SIZE)
        val from = page.coerceAtLeast(0)
        val slice = moneyService.ledgerFor(scope.legs, TYPES, from, bounded)

        return SponsorStatementPageDto(
            items = slice.content.map(scope::row),
            page = from,
            size = bounded,
            hasMore = slice.hasNext(),
        )
    }

    /** The same lines for a download: the newest [MAX_EXPORT_ROWS] of them. */
    fun export(
        slug: String,
        userId: Long,
        campaignId: Long?,
    ): List<SponsorStatementRowDto> {
        val scope = scope(guard.require(slug, userId, SponsorCapability.VIEW).sponsor, campaignId)

        return moneyService.ledgerFor(scope.legs, TYPES, 0, MAX_EXPORT_ROWS).content.map(scope::row)
    }

    /**
     * The campaigns and events a statement covers, and the legs they read.
     *
     * With a campaign: that campaign, and the events attached to it. Without
     * one: every campaign of the brand and every event it funded, attached to
     * a campaign or not. Three queries either way, however many campaigns and
     * events there are; the ledger is then read in one more.
     */
    private fun scope(
        sponsor: Sponsor,
        campaignId: Long?,
    ): Scope {
        val sponsorId = sponsor.id!!

        val campaigns =
            if (campaignId == null) {
                campaignRepository.findAllBySponsorIdOrderByCreatedAtDescIdDesc(sponsorId)
            } else {
                listOf(require(sponsorId, campaignId))
            }

        val attached =
            if (campaignId == null) {
                campaignEventRepository.findAllByCampaignSponsorId(sponsorId)
            } else {
                campaignEventRepository.findAllByCampaignId(campaignId)
            }

        // The ids, not "the brand's events": a campaign with no events yet asks
        // for none, and gets none.
        val events = tournamentQueryService.sponsorLedgerLegs(sponsorId, campaignId?.let { attached.map { it.tournamentId } })

        return Scope(
            campaigns = campaigns.associateBy { it.id!! },
            campaignOfEvent = attached.associate { it.tournamentId to it.campaign.id!! },
            events = events.associateBy { it.tournamentId },
        )
    }

    /**
     * A campaign of another brand is a 404, as everywhere else in the
     * cabinet: the id space must not say which brands are running what.
     */
    private fun require(
        sponsorId: Long,
        campaignId: Long,
    ): SponsorCampaign {
        val campaign =
            campaignRepository.findById(campaignId).orElse(null)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")

        if (campaign.sponsor.id != sponsorId) {
            throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")
        }

        return campaign
    }

    private class Scope(
        val campaigns: Map<Long, SponsorCampaign>,
        /** Which campaign an attached event belongs to, by event id. */
        val campaignOfEvent: Map<String, Long>,
        val events: Map<String, SponsorLedgerLeg>,
    ) {
        val legs: List<LedgerLeg> =
            campaigns.values.mapNotNull { campaign ->
                campaign.fundedByUserId?.let { LedgerLeg(MoneyService.REF_SPONSORSHIP, campaign.id!!.toString(), it) }
            } + events.values.map { LedgerLeg(MoneyService.REF_TOURNAMENT, it.tournamentId, it.funderUserId) }

        /**
         * One line. A kind the money paths never write under that reference
         * keeps the ledger's own type name — the client shows "Other" — rather
         * than vanish: a dropped row would leave the statement short of what
         * the balance moved.
         */
        fun row(entry: LedgerEntry): SponsorStatementRowDto {
            val isEvent = entry.referenceType == MoneyService.REF_TOURNAMENT
            val event = if (isEvent) events[entry.referenceId] else null
            val campaignId = if (isEvent) campaignOfEvent[entry.referenceId] else entry.referenceId.toLongOrNull()
            val campaign = campaignId?.let(campaigns::get)

            return SponsorStatementRowDto(
                at = entry.at.toEpochMilli(),
                kind = SponsorStatementKind.of(entry.referenceType, entry.type)?.name ?: entry.type.name,
                amount = entry.amount.setScale(2, RoundingMode.HALF_UP),
                campaignId = campaign?.id,
                campaignName = campaign?.name,
                tournamentId = event?.tournamentId,
                tournamentName = event?.name,
                payer = entry.nickname,
                mixed = event?.mixed ?: false,
            )
        }
    }

    private companion object {
        const val MAX_PAGE_SIZE = 100

        /** The CSV's ceiling (contract: ≤ 5,000 rows), newest first. */
        const val MAX_EXPORT_ROWS = 5_000

        /** Both kinds of leg are read in one query; [SponsorStatementKind.of] checks the pairing per row. */
        val TYPES = SponsorStatementKind.CAMPAIGN_TYPES + SponsorStatementKind.EVENT_TYPES
    }
}
