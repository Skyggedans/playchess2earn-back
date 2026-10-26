package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.tournament.SponsorFunding
import com.playchess2earn.chess.tournament.SponsorFundingRefusal
import com.playchess2earn.chess.tournament.SponsorFundingResult
import com.playchess2earn.chess.tournament.SponsorFundingResult.Funded
import com.playchess2earn.chess.tournament.SponsorFundingResult.Refused
import com.playchess2earn.chess.tournament.SponsorPort
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Instant

/**
 * Answers `tournament`'s one question about a brand.
 *
 * **Deliberately not fail-soft**, unlike the adapters on the notification and
 * scoring paths. Those swallow a failure because a downstream bug must not
 * break a game; this one sits on the money path, and swallowing here would
 * create a tournament advertising a prize contribution that nobody was charged
 * for. Every refusal is a [Refused] with a reason; the caller throws on it and
 * never proceeds without the brand.
 */
@Component
class SponsorTournamentAdapter(
    private val sponsorRepository: SponsorRepository,
    private val memberRepository: SponsorMemberRepository,
    private val properties: SponsorProperties,
    private val moneyProperties: MoneyProperties,
    private val campaignService: SponsorCampaignService,
    private val gates: SponsorGates,
) : SponsorPort {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun attachToCampaign(campaignId: Long, tournamentId: String, boost: BigDecimal): Boolean =
        campaignService.attachEvent(campaignId, tournamentId, boost)

    override fun resolveFunding(
        sponsorId: Long,
        campaignId: Long?,
        actorUserId: Long,
        youth: Boolean,
        eventStartsAt: Instant,
    ): SponsorFundingResult {
        // The first three refusals all read as NOT_ALLOWED on purpose. A brand
        // that does not exist, one that is not verified and one the caller has
        // the wrong role on must be indistinguishable from outside — see
        // SponsorFundingRefusal.
        //
        // All of them are answered without the brand's row lock. That row is
        // the bottleneck of everything the brand's team does, and a refusal
        // taken under it let any signed-in stranger stall a brand's launches,
        // cancels, attaches and mission buys for as long as they cared to keep
        // naming it (EG-628). Nothing here holds money, so there is nothing to
        // serialize yet.
        val unlocked =
            sponsorRepository.findById(sponsorId).orElse(null) ?: return Refused(SponsorFundingRefusal.NOT_ALLOWED)

        if (!unlocked.canSpend) {
            log.debug("Brand {} cannot spend: status {}, category {}", sponsorId, unlocked.status, unlocked.category)

            return Refused(SponsorFundingRefusal.NOT_ALLOWED)
        }

        val actor = memberRepository.findBySponsorIdAndUserId(sponsorId, actorUserId)

        if (actor == null || !actor.role.canSpend) return Refused(SponsorFundingRefusal.NOT_ALLOWED)

        // No billing member means nobody's balance to hold the contribution on.
        val billing =
            memberRepository.findBySponsorIdAndIsBillingTrue(sponsorId)
                ?: return Refused(SponsorFundingRefusal.NO_BILLING_MEMBER)

        // Booking against a campaign locks the brand's row before this
        // transaction holds anybody's balance, and before the campaign is read
        // (EG-605). A receipt and the sweep close a campaign under the same
        // lock and then settle its fee, so an event booked as the campaign
        // closes is either counted by the close or refused by it, and the two
        // take their locks in one order.
        //
        // The brand is re-read there, and asked again whether it may spend:
        // the unlocked answer above is the one from before the wait, and a
        // close that committed while this request waited for the lock must be
        // seen before a penny of the brand's is held against it.
        val sponsor =
            if (campaignId != null) {
                sponsorRepository
                    .findByIdForUpdate(sponsorId)
                    ?.takeIf { it.canSpend }
                    ?: return Refused(SponsorFundingRefusal.NOT_ALLOWED)
            } else {
                unlocked
            }

        // A named campaign has to be this brand's and has to be running. A
        // request naming one that is neither is refused rather than quietly
        // funded outside any campaign, which would put money against a plan the
        // brand thinks it is reconciling.
        val remaining = campaignId?.let {
            campaignService.remainingBudget(sponsorId, it) ?: return Refused(SponsorFundingRefusal.CAMPAIGN_NOT_LIVE)
        }

        // The campaign is running and still takes events; this one may begin
        // after the term the brand bought, and the campaign waits for every
        // event it holds before it closes (EG-627). Asked after the budget, so
        // a campaign that is not running keeps its own reason.
        if (campaignId != null && !campaignService.termCoversEventStarting(sponsorId, campaignId, eventStartsAt)) {
            return Refused(SponsorFundingRefusal.EVENT_AFTER_CAMPAIGN_TERM)
        }

        // Gate 2 (EG-602), asked last on purpose. Only somebody who may spend
        // for the brand hears about its category, so a stranger asking for a
        // youth event still gets NOT_ALLOWED. A campaign's missions are read
        // only once the campaign is known to be this brand's and running.
        if (youth) {
            gates.youthRefusal(sponsor, campaignId)?.let { return Refused(it.asFundingRefusal()) }
        }

        return Funded(
            SponsorFunding(
                sponsorId = sponsorId,
                slug = sponsor.slug,
                name = sponsor.name,
                logoUrl = sponsor.logoUrl,
                accent = sponsor.accent,
                funder = billing.user,
                maxBoostUsd = properties.maxEventBoost,
                minBoostUsd = properties.minEventBoost,
                campaignId = campaignId,
                remainingCampaignBudget = remaining,
                // ANDed here so `tournament` never reads SponsorProperties, which
                // would be a real import edge for the sake of one boolean.
                moneyAllowed = properties.enforce && moneyProperties.enforce,
            ),
        )
    }
}

/** The tournament create path's name for a gate 2 refusal; the two enums share their names. */
private fun SponsorGateRefusal.asFundingRefusal(): SponsorFundingRefusal =
    when (this) {
        SponsorGateRefusal.YOUTH_CATEGORY -> SponsorFundingRefusal.YOUTH_CATEGORY
        SponsorGateRefusal.YOUTH_MONEY_MISSION -> SponsorFundingRefusal.YOUTH_MONEY_MISSION
    }
