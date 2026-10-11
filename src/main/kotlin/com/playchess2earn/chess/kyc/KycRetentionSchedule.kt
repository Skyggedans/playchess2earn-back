package com.playchess2earn.chess.kyc

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Sweeps decided submissions past their retention window.
 *
 * Reads almost nothing on almost every run — the index it uses is partial for
 * exactly that reason — and that is the intended shape: the alternative is
 * identity documents accumulating for the life of the deployment because nobody
 * scheduled their removal.
 */
@Component
class KycRetentionSchedule(
    private val kycRetentionService: KycRetentionService,
) {
    @Scheduled(cron = "\${kyc.purge-cron:0 15 4 * * *}")
    @SchedulerLock(name = "kycDocumentPurge", lockAtLeastFor = "PT5M", lockAtMostFor = "PT30M")
    fun purge() {
        runCatching { kycRetentionService.purgeExpired() }
            .onSuccess { if (it > 0) log.info("Purged the documents of {} decided submissions", it) }
            .onFailure { log.warn("Could not purge KYC documents", it) }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(KycRetentionSchedule::class.java)
    }
}
