package com.playchess2earn.chess.crypto

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component
import java.time.Clock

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
    private val cryptoReconciliationService: CryptoReconciliationService,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    init {
        Gauge
            .builder("pc2e.crypto.ledger.total.usd") { cryptoReconciliationService.ledgerTotalUsd().toDouble() }
            .description("Total USD owed to users (available + pending)")
            .strongReference(true)
            .register(registry)

        Gauge
            .builder("pc2e.crypto.deposits.unswept.usd") { cryptoReconciliationService.unsweptDepositsUsd().toDouble() }
            .description("Credited funds still on user addresses, awaiting sweep")
            .strongReference(true)
            .register(registry)

        Gauge
            .builder("pc2e.crypto.withdrawals.pending.usd") { cryptoReconciliationService.pendingWithdrawalsUsd().toDouble() }
            .description("USD held for in-flight withdrawals")
            .strongReference(true)
            .register(registry)

        CryptoNetwork.entries.forEach { network ->
            Gauge
                .builder("pc2e.crypto.sync.lag") {
                    val state = cryptoSyncStateRepository.findByNetwork(network)

                    if (state == null) 0.0 else (state.latestKnownBlock - state.lastProcessedBlock).toDouble()
                }.description("Deposit-monitor block lag behind the chain head")
                .tag("network", network.name)
                .strongReference(true)
                .register(registry)
        }

        Gauge
            .builder("pc2e.crypto.deposits.pending") {
                cryptoDepositRepository
                    .countByStatusIn(listOf(CryptoDepositStatus.DETECTED, CryptoDepositStatus.CONFIRMED))
                    .toDouble()
            }.description("Deposits detected/confirmed but not yet credited")
            .strongReference(true)
            .register(registry)
    }
}
