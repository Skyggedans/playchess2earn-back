package com.playchess2earn.chess.crypto.schedulers

import com.playchess2earn.chess.crypto.CryptoProperties
import com.playchess2earn.chess.crypto.CryptoReconciliationService
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Logs a reconciliation snapshot on a schedule so it can be alerted on. Runs only
 * when a network is enabled, once cluster-wide via @SchedulerLock. The live
 * gauges are in CryptoMetrics; this is the periodic audit trail.
 */
@Component
class CryptoReconciliationSchedule(
    private val cryptoReconciliationService: CryptoReconciliationService,
    private val cryptoProperties: CryptoProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedRateString = "\${crypto.reconciliation.check-rate-ms:3600000}")
    @SchedulerLock(
        name = "cryptoReconciliation",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${crypto.reconciliation.check-rate-ms:3600000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${crypto.reconciliation.check-rate-ms:3600000}', 'PT10M')}",
    )
    fun run() {
        if (!cryptoProperties.networks.eth.enabled && !cryptoProperties.networks.trx.enabled) return

        log.info(
            "Crypto reconciliation: ledger={} USD, unswept deposits={} USD, pending withdrawals={} USD",
            cryptoReconciliationService.ledgerTotalUsd(),
            cryptoReconciliationService.unsweptDepositsUsd(),
            cryptoReconciliationService.pendingWithdrawalsUsd(),
        )
    }
}
