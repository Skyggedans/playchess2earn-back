package com.playchess2earn.chess.crypto.schedulers

import com.playchess2earn.chess.crypto.CryptoDepositMonitor
import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoProperties
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component


/**
 * Drives the deposit monitors — one method per network because the poll
 * intervals differ (ETH 30s, TRX 15s). `fixedDelay` (not rate) prevents a slow
 * RPC tick from overlapping the next. `@SchedulerLock` runs the poll once
 * cluster-wide: the idempotency keys make multi-node polling safe but it would
 * waste RPC credits, and the single-instance guarantee is what makes the
 * detect → confirm → credit path free of concurrent double-credits.
 */
@Component
class CryptoDepositMonitorSchedule(
    monitors: List<CryptoDepositMonitor>,
    private val cryptoProperties: CryptoProperties,
) {
    private val monitorsByNetwork = monitors.associateBy { it.network }

    @Scheduled(fixedDelayString = "#{\${crypto.networks.eth.poll-interval-seconds:30} * 1000}")
    @SchedulerLock(
        name = "cryptoDepositMonitorEth",
        lockAtLeastFor = "#{@lockWindows.atLeast(\${crypto.networks.eth.poll-interval-seconds:30} * 1000)}",
        lockAtMostFor = "#{@lockWindows.atMost(\${crypto.networks.eth.poll-interval-seconds:30} * 1000, 'PT5M')}",
    )
    fun monitorEth() {
        if (!cryptoProperties.networks.eth.enabled) return

        monitorsByNetwork[CryptoNetwork.ETH]?.tick()
    }

    @Scheduled(fixedDelayString = "#{\${crypto.networks.trx.poll-interval-seconds:15} * 1000}")
    @SchedulerLock(
        name = "cryptoDepositMonitorTrx",
        lockAtLeastFor = "#{@lockWindows.atLeast(\${crypto.networks.trx.poll-interval-seconds:15} * 1000)}",
        lockAtMostFor = "#{@lockWindows.atMost(\${crypto.networks.trx.poll-interval-seconds:15} * 1000, 'PT5M')}",
    )
    fun monitorTrx() {
        if (!cryptoProperties.networks.trx.enabled) return

        monitorsByNetwork[CryptoNetwork.TRX]?.tick()
    }
}
