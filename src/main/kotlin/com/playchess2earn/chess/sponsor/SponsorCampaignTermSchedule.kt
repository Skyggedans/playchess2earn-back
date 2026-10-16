package com.playchess2earn.chess.sponsor

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Ends the campaigns no receipt will end (EG-606, EG-605).
 *
 * A campaign is closed by the receipt of its last event. A Series Partner
 * campaign that never got an event never gets a receipt either, and would hold
 * the brand's fee and mission money for ever; one whose events all settled
 * inside its term got its last receipt too early. And an event that ended with
 * no sponsor money on it sends no receipt at all — with brand money off, that
 * is every brand event — so a campaign without a term holding only such events
 * would never close. Once an hour this hands every live campaign past its term,
 * and every live campaign without a term that holds events, to
 * [SponsorCampaignService.completeIfSettled], which still waits for an event
 * that is running. A campaign without a term or events is not handed over: it
 * is still open for its first.
 *
 * Each campaign closes in its own transaction, so one that fails is logged and
 * retried on the next pass while the rest close. Locked cluster-wide on the
 * EG-530 window, as `MissionWatchSchedule` is: two replicas closing the same
 * campaign at once would race on its hold.
 */
@Component
class SponsorCampaignTermSchedule(
    private val campaignService: SponsorCampaignService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${sponsor.term-sweep-rate:PT1H}")
    @SchedulerLock(
        name = "sponsorCampaignTermSweep",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${sponsor.term-sweep-rate:PT1H}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${sponsor.term-sweep-rate:PT1H}', 'PT10M')}",
    )
    fun sweep() {
        campaignService.liveIdsToSweep().forEach { campaignId ->
            try {
                campaignService.completeIfSettled(campaignId)
            } catch (e: Exception) {
                log.warn("Campaign {} was due to close but did not: {}", campaignId, e.message, e)
            }
        }
    }
}
