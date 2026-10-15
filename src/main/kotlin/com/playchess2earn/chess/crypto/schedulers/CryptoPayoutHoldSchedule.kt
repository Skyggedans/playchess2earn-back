package com.playchess2earn.chess.crypto.schedulers

import com.playchess2earn.chess.crypto.CryptoWithdrawalService
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Releases withdrawals whose timed hold has run out, and those still waiting
 * for an identity check that has nothing left to wait for.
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
 * The second half is the backstop of the KYC release (EG-587). The approval's
 * listener releases the waiting request first, but a request filed while the
 * approval was committing is not there yet when the listener looks, and the
 * event does not come again. So each tick releases what still waits on an
 * account that is verified by now, or everything waiting once the allowance is
 * no longer enforced. The release re-checks under the row lock, so the
 * listener and the sweep at once release a request once.
 *
 * One instance cluster-wide via @SchedulerLock; one transaction and one try/catch
 * per row (per account for the KYC release), in the shape the other crypto
 * schedules established.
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

        cryptoWithdrawalService.releasableAwaitingKycUserIds().forEach { userId ->
            try {
                val released = cryptoWithdrawalService.releaseAwaitingKyc(userId)

                if (released > 0) log.info("{} withdrawal(s) of user {} released from the identity-check wait by the sweep", released, userId)
            } catch (e: Exception) {
                log.warn("Withdrawals of user {} waiting for the identity check could not be released: {}", userId, e.message)
            }
        }
    }
}
