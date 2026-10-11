package com.playchess2earn.chess.crypto.schedulers

import com.playchess2earn.chess.crypto.CryptoWithdrawalConfirmationService
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.Date

/**
 * Clears out spent and expired confirmation challenges.
 *
 * They are short-lived permission slips, and each one carries a hash bound to a
 * payout destination. Keeping them for the life of the deployment would build a
 * record nobody needs out of data nobody should hold twice.
 */
@Component
class CryptoWithdrawalConfirmationSchedule(
    private val cryptoWithdrawalConfirmationService: CryptoWithdrawalConfirmationService,
) {
    @Scheduled(cron = "\${crypto.withdrawal.confirmation.purge-cron:0 30 3 * * *}")
    @SchedulerLock(name = "cryptoWithdrawalConfirmationPurge", lockAtLeastFor = "PT5M", lockAtMostFor = "PT10M")
    fun purge() {
        val before = Date(System.currentTimeMillis() - RETENTION_MILLIS)

        runCatching { cryptoWithdrawalConfirmationService.purgeOlderThan(before) }
            .onSuccess { if (it > 0) log.info("Purged {} spent withdrawal confirmations", it) }
            .onFailure { log.warn("Could not purge withdrawal confirmations", it) }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(CryptoWithdrawalConfirmationSchedule::class.java)

        const val RETENTION_MILLIS = 30L * 24 * 60 * 60 * 1000
    }
}
