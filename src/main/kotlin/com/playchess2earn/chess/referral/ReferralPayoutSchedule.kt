package com.playchess2earn.chess.referral

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Periodically pays out cleared referral rewards. Single instance cluster-wide
 * via @SchedulerLock; each referral is credited in its own transaction so one
 * failure doesn't block the rest of the batch.
 */
@Component
class ReferralPayoutSchedule(
    private val referralPayoutService: ReferralPayoutService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${referral.payout.check-rate-ms:3600000}")
    @SchedulerLock(
        name = "referralPayout",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${referral.payout.check-rate-ms:3600000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${referral.payout.check-rate-ms:3600000}', 'PT10M')}",
    )
    fun payout() {
        referralPayoutService.pendingPayoutIds().forEach { referralId ->
            try {
                referralPayoutService.creditReferral(referralId)
            } catch (e: Exception) {
                log.warn("Referral {} payout failed: {}", referralId, e.message)
            }
        }
    }
}
