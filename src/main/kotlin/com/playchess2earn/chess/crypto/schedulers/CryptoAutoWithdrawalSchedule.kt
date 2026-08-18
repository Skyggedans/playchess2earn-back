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
    @SchedulerLock(name = "cryptoAutoWithdrawal", lockAtLeastFor = "PT30S", lockAtMostFor = "PT10M")
    fun file() {
        if (!cryptoProperties.withdrawal.enabled) return

        cryptoAutoWithdrawalService.findAllEnabledIds().forEach { id ->
            try {
                cryptoAutoWithdrawalService.fileFor(id)
            } catch (e: Exception) {
                log.warn("Auto-withdrawal {} skipped: {}", id, e.message)
            }
        }
    }
}
