package com.playchess2earn.chess.crypto.schedulers

import com.playchess2earn.chess.crypto.CryptoAutoWithdrawalService
import com.playchess2earn.chess.crypto.CryptoProperties
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Files the withdrawals that standing instructions are due. Single instance
 * cluster-wide via @SchedulerLock; each user runs in its own transaction so one
 * refusal — a payout hold, a spent daily limit — doesn't cost the rest of the
 * batch its hour.
 */
@Component
class CryptoAutoWithdrawalSchedule(
    private val cryptoAutoWithdrawalService: CryptoAutoWithdrawalService,
    private val cryptoProperties: CryptoProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${crypto.auto-withdrawal.check-rate-ms:3600000}")
    @SchedulerLock(
        name = "cryptoAutoWithdrawal",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${crypto.auto-withdrawal.check-rate-ms:3600000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${crypto.auto-withdrawal.check-rate-ms:3600000}', 'PT10M')}",
    )
    fun file() {
        // Two independent switches: withdrawal.enabled also stops every manual
        // withdrawal, a bigger hammer than stopping just the standing
        // instructions should require. auto-withdrawal.enabled is the one an
        // operator reaches for to halt this batch without touching the other.
        if (!cryptoProperties.withdrawal.enabled) return
        if (!cryptoProperties.autoWithdrawal.enabled) return

        cryptoAutoWithdrawalService.findAllEnabledIds().forEach { id ->
            try {
                // Filed and announced by runFor itself; the tick only drives the loop.
                val _ = cryptoAutoWithdrawalService.fileFor(id)
            } catch (e: Exception) {
                log.warn("Auto-withdrawal {} skipped: {}", id, e.message)
            }
        }
    }
}
