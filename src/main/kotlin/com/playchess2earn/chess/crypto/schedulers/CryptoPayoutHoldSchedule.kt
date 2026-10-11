package com.playchess2earn.chess.crypto.schedulers

import com.playchess2earn.chess.crypto.CryptoWithdrawalService
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Releases withdrawals whose timed hold has run out.
 *
 * This is what makes the profile's "withdrawals held 48 h" a term rather than a
 * queue. Without it a delayed hold would be indistinguishable from an indefinite
 * one — the request would sit in REQUESTED until an admin happened to look, which
 * is the promise the copy explicitly does not make.
 *
 * Every release re-checks the hold first: a request can sit for two days, and a
 * fair-play review may have opened in the meantime. A clock running out is
 * permission to look again, not permission to pay.
 *
 * One instance cluster-wide via @SchedulerLock; one transaction and one try/catch
 * per row, in the shape the other crypto schedules established.
 */
@Component
class CryptoPayoutHoldSchedule(
    private val cryptoWithdrawalService: CryptoWithdrawalService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${crypto.payout-hold.check-rate-ms:300000}")
    @SchedulerLock(
        name = "cryptoPayoutHold",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${crypto.payout-hold.check-rate-ms:300000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${crypto.payout-hold.check-rate-ms:300000}', 'PT10M')}",
    )
    fun release() {
        cryptoWithdrawalService.expiredHoldIds().forEach { id ->
            try {
                if (cryptoWithdrawalService.releaseExpiredHold(id)) {
                    log.info("Withdrawal {} released after its hold expired", id)
                }
            } catch (e: Exception) {
                log.warn("Withdrawal {} could not be released after its hold expired: {}", id, e.message)
            }
        }
    }
}
