package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.tournament.SponsorFunding
import com.playchess2earn.chess.tournament.SponsorPort
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.math.BigDecimal

/**
 * Answers `tournament`'s one question about a brand.
 *
 * **Deliberately not fail-soft**, unlike the adapters on the notification and
 * scoring paths. Those swallow a failure because a downstream bug must not
 * break a game; this one sits on the money path, and swallowing here would
 * create a tournament advertising a prize contribution that nobody was charged
 * for. Every refusal collapses to null, and null means refuse the request.
 */
@Component
class SponsorTournamentAdapter(
    private val sponsorRepository: SponsorRepository,
    private val memberRepository: SponsorMemberRepository,
    private val properties: SponsorProperties,
    private val moneyProperties: MoneyProperties,
    private val campaignService: SponsorCampaignService,
) : SponsorPort {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun attachToCampaign(campaignId: Long, tournamentId: String, boost: BigDecimal): Boolean =
        campaignService.attachEvent(campaignId, tournamentId, boost)

    override fun resolveFunding(sponsorId: Long, campaignId: Long?, actorUserId: Long): SponsorFunding? {
        val sponsor = sponsorRepository.findById(sponsorId).orElse(null) ?: return null

        if (!sponsor.canSpend) {
            log.debug("Brand {} cannot spend: status {}, category {}", sponsorId, sponsor.status, sponsor.category)

            return null
        }

        val actor = memberRepository.findBySponsorIdAndUserId(sponsorId, actorUserId)

        if (actor == null || !actor.role.canSpend) return null

        // No billing member means nobody's balance to hold the contribution on.
        val billing = memberRepository.findBySponsorIdAndIsBillingTrue(sponsorId) ?: return null

        // A named campaign has to be this brand's and has to be running. A
        // request naming one that is neither is refused rather than quietly
        // funded outside any campaign, which would put money against a plan the
        // brand thinks it is reconciling.
        val remaining = campaignId?.let {
            campaignService.remainingBudget(sponsorId, it) ?: return null
        }

        return SponsorFunding(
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
        )
    }
}
