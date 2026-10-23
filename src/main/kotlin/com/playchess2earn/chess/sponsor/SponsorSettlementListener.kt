package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.event.TournamentSponsorSettledEvent
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import java.util.Date

/**
 * Writes down what a settled tournament did with a brand's contribution.
 *
 * The money has already moved by the time this runs — `tournament` decides,
 * `sponsor` records. That is why it is an event and not a port: the bookkeeping
 * must not be able to break settlement, and if a listener ever drops one the
 * ledger still has the truth to rebuild from.
 *
 * **No `@Transactional` here.** `@ApplicationModuleListener` already implies
 * `REQUIRES_NEW`, and a second one stops the application context from starting
 * — `ModuleListenerAnnotationTest` fails the build rather than letting that
 * reach a deploy.
 *
 * Idempotent on the receipt's `UNIQUE(tournament_id)`: events re-publish, and a
 * second receipt would double every figure the brand's dashboard shows.
 */
@Component
class SponsorSettlementListener(
    private val sponsorRepository: SponsorRepository,
    private val settlementRepository: SponsorSettlementRepository,
    private val campaignRepository: SponsorCampaignRepository,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val campaignService: SponsorCampaignService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @ApplicationModuleListener
    fun onTournamentSponsorSettled(event: TournamentSponsorSettledEvent) {
        // Locked first, as every writer of a brand's campaigns locks it
        // (EG-605): two of a campaign's events settling at once each added
        // their money to the total they had read, and one was lost; and the
        // sweep closing the campaign now waits for this receipt, or this for it.
        val sponsor = sponsorRepository.findByIdForUpdate(event.sponsorId)

        if (sponsor == null) {
            log.warn("Settled tournament {} names brand {}, which is gone", event.tournamentId, event.sponsorId)

            return
        }

        // Read under the lock, never before it (EG-624). A redelivery that
        // looked first passed the check on a snapshot older than the receipt
        // the delivery ahead of it was about to commit, then waited here and
        // died on `uq_sponsor_settlements_tournament` — a dead letter, where
        // this check exists to let it skip cleanly.
        if (settlementRepository.existsByTournamentId(event.tournamentId)) {
            log.debug("Sponsorship for {} is already recorded", event.tournamentId)

            return
        }

        val now = Date()
        val campaignEvent = campaignEventRepository.findByTournamentId(event.tournamentId)

        settlementRepository.save(
            SponsorSettlement(
                sponsorId = event.sponsorId,
                campaignId = campaignEvent?.campaign?.id,
                tournamentId = event.tournamentId,
                funderUserId = event.funderUserId,
                boostPromised = event.boostPromised,
                boostPaid = event.boostPaid,
                boostRefunded = event.boostRefunded,
                paidAt = now,
            ),
        )

        campaignEvent?.let { attached ->
            val campaign = attached.campaign

            // Only what the campaign put in is the campaign's to book. An event
            // the brand added from the campaign builder is in it at no boost
            // (EG-605), and its own money settles as it always did: booked here,
            // paid + refunded would pass the zero the campaign promised,
            // `ck_sponsor_campaign_events_settled` would refuse the row, the
            // receipt would roll back with it, and the event would dead-letter.
            if (attached.boost.signum() > 0) {
                campaignEventRepository.save(
                    attached.copy(paidAmount = event.boostPaid, refundedAmount = event.boostRefunded),
                )

                campaignRepository.save(
                    campaign.copy(
                        spentBoost = campaign.spentBoost.add(event.boostPaid),
                        refundedBoost = campaign.refundedBoost.add(event.boostRefunded),
                    ),
                )
            }

            // Nobody decides a campaign is over; the last receipt does. Called
            // after the receipt is saved, because "settled" is read from the
            // receipts and this one has to be among them.
            campaignService.completeIfSettled(campaign.id!!)
        }

        // "Sponsor since March 2024" dates from the first event a brand
        // actually funded, not from the day it filled in a form. Only set once.
        if (sponsor.sponsorSince == null && event.boostPaid > java.math.BigDecimal.ZERO) {
            sponsorRepository.save(sponsor.copy(sponsorSince = now))
        }
    }
}
