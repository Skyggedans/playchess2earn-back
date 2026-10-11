package com.playchess2earn.chess.crypto.schedulers

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoProperties
import com.playchess2earn.chess.crypto.CryptoSweepService
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Runs the sweep for each enabled network. `@SchedulerLock` (single instance
 * cluster-wide) plus the per-deposit status guards keep sweeps free of double
 * broadcasts; `lockAtMostFor` is generous because on-chain calls are slow.
 */
@Component
class CryptoSweepScheduler(
    private val cryptoSweepService: CryptoSweepService,
    private val cryptoProperties: CryptoProperties,
) {
    @Scheduled(fixedDelayString = "\${crypto.sweep.interval-ms:60000}")
    @SchedulerLock(
        name = "cryptoSweep",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${crypto.sweep.interval-ms:60000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${crypto.sweep.interval-ms:60000}', 'PT10M')}",
    )
    fun sweep() {
        if (cryptoProperties.networks.eth.enabled) cryptoSweepService.sweepPending(CryptoNetwork.ETH)
        if (cryptoProperties.networks.trx.enabled) cryptoSweepService.sweepPending(CryptoNetwork.TRX)
    }
}
