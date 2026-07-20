package com.playchess2earn.chess.crypto

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component


/**
 * Crypto-wallet gauges Boot's auto-instrumentation doesn't cover. All read the
 * DB (small tables) on scrape, never the chain, so scraping is cheap and safe.
 *
 * - `pc2e.crypto.sync.lag{network}` — chain head minus last processed block.
 * - `pc2e.crypto.deposits.pending` — detected/confirmed deposits not yet credited;
 *   a steady climb means the confirm → credit path is stuck.
 */
@Component
class CryptoMetrics(
    registry: MeterRegistry,
    private val cryptoSyncStateRepository: CryptoSyncStateRepository,
    private val cryptoDepositRepository: CryptoDepositRepository,
) {
    init {
        CryptoNetwork.entries.forEach { network ->
            Gauge.builder("pc2e.crypto.sync.lag") {
                val state = cryptoSyncStateRepository.findByNetwork(network)

                if (state == null) 0.0 else (state.latestKnownBlock - state.lastProcessedBlock).toDouble()
            }
                .description("Deposit-monitor block lag behind the chain head")
                .tag("network", network.name)
                .strongReference(true)
                .register(registry)
        }

        Gauge.builder("pc2e.crypto.deposits.pending") {
            cryptoDepositRepository
                .countByStatusIn(listOf(CryptoDepositStatus.DETECTED, CryptoDepositStatus.CONFIRMED))
                .toDouble()
        }
            .description("Deposits detected/confirmed but not yet credited")
            .strongReference(true)
            .register(registry)
    }
}
