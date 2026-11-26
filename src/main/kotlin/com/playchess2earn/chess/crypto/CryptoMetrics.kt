package com.playchess2earn.chess.crypto

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/**
 * Crypto-wallet gauges Boot's auto-instrumentation doesn't cover. All read the
 * DB (small tables) on scrape, never the chain, so scraping is cheap and safe.
 *
 * - `pc2e.crypto.sync.lag{network}` — chain head minus last processed block.
 * - `pc2e.crypto.sync.age.seconds{network}` — how long ago the deposit monitor
 *   last saved its sync point. It saves on every tick that reached the node,
 *   so this climbs when the node is down or refusing us, while the lag, which
 *   still reads the last head seen, stays put; the alert CryptoChainSyncStalled
 *   reads it (EG-859). Zero for a network that never synced.
 * - `pc2e.crypto.deposits.pending` — detected/confirmed deposits not yet credited;
 *   a steady climb means the confirm → credit path is stuck.
 * - `pc2e.crypto.addresses.shared` — wallet addresses more than one account has
 *   withdrawn to or deposited from; the alert CryptoSharedWalletAddress reads
 *   it (EG-844). A flag for review, never a block.
 * - `pc2e.crypto.withdrawals.processing.oldest.seconds{network}` — how long the
 *   oldest PROCESSING withdrawal has waited for its receipt; the alert
 *   CryptoWithdrawalStuck reads it (EG-514).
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
            .builder("pc2e.crypto.addresses.shared") { cryptoWithdrawalRepository.countSharedAddresses().toDouble() }
            .description("Wallet addresses used by more than one account")
            .strongReference(true)
            .register(registry)

        Gauge
            .builder("pc2e.crypto.deposits.pending") {
                cryptoDepositRepository
                    .countByStatusIn(listOf(CryptoDepositStatus.DETECTED, CryptoDepositStatus.CONFIRMED))
                    .toDouble()
            }.description("Deposits detected/confirmed but not yet credited")
            .strongReference(true)
            .register(registry)

        CryptoNetwork.entries.forEach { network ->
            Gauge
                .builder("pc2e.crypto.sync.age.seconds") { syncAgeSeconds(network) }
                .description("How long ago the deposit monitor last saved its sync point")
                .tag("network", network.name)
                .strongReference(true)
                .register(registry)
        }

        CryptoNetwork.entries.forEach { network ->
            Gauge
                .builder("pc2e.crypto.withdrawals.processing.oldest.seconds") { oldestProcessingSeconds(network) }
                .description("How long the oldest PROCESSING withdrawal has waited for its receipt")
                .tag("network", network.name)
                .strongReference(true)
                .register(registry)
        }
    }

    private fun syncAgeSeconds(network: CryptoNetwork): Double {
        val saved = cryptoSyncStateRepository.findByNetwork(network)?.updatedAt ?: return 0.0

        return Duration.between(saved.toInstant(), clock.instant()).seconds.toDouble()
    }

    private fun oldestProcessingSeconds(network: CryptoNetwork): Double {
        val oldest =
            cryptoWithdrawalRepository
                .findAllByStatus(CryptoWithdrawalStatus.PROCESSING)
                .filter { it.network == network }
                .mapNotNull { it.submittedAt }
                .minOrNull() ?: return 0.0

        return Duration.between(oldest.toInstant(), clock.instant()).seconds.toDouble()
    }
}
