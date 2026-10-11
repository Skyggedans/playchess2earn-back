package com.playchess2earn.chess.crypto.schedulers

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoProperties
import com.playchess2earn.chess.crypto.CryptoWithdrawalProcessor
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Runs the withdrawal processor for each enabled network. `@SchedulerLock`
 * (single instance) plus per-row status guards keep broadcasts from being
 * duplicated; `lockAtMostFor` exceeds a worst-case broadcast+poll batch so a
 * second node can't re-process the same APPROVED rows.
 */
@Component
class CryptoWithdrawalSchedule(
    private val cryptoWithdrawalProcessor: CryptoWithdrawalProcessor,
    private val cryptoProperties: CryptoProperties,
) {
    @Scheduled(fixedDelayString = "\${crypto.withdrawal.check-rate-ms:60000}")
    @SchedulerLock(
        name = "cryptoWithdrawal",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${crypto.withdrawal.check-rate-ms:60000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${crypto.withdrawal.check-rate-ms:60000}', 'PT5M')}",
    )
    fun run() {
        if (!cryptoProperties.withdrawal.enabled) return

        if (cryptoProperties.networks.eth.enabled) cryptoWithdrawalProcessor.process(CryptoNetwork.ETH)
        if (cryptoProperties.networks.trx.enabled) cryptoWithdrawalProcessor.process(CryptoNetwork.TRX)
    }
}
