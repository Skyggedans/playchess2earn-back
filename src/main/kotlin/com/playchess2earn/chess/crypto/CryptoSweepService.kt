package com.playchess2earn.chess.crypto

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Drives sweeps for one network. Each deposit is advanced in isolation (its own
 * try/catch and its own repository write, no shared transaction) so one stuck
 * deposit never blocks the rest of the batch.
 *
 * A CREDITED deposit below the sweep threshold is left in place (not worth the
 * gas); above it, [CryptoSweeper.sweep] funds gas then broadcasts the transfer,
 * and once a sweep tx exists [CryptoSweeper.pollSweep] finalises it.
 */
@Service
class CryptoSweepService(
    sweepers: List<CryptoSweeper>,
    private val cryptoProperties: CryptoProperties,
    private val cryptoDepositRepository: CryptoDepositRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val sweepersByNetwork = sweepers.associateBy { it.network }

    fun sweepPending(network: CryptoNetwork) {
        val sweeper = sweepersByNetwork[network] ?: return
        val threshold = cryptoProperties.network(network).sweepThresholdUsd

        cryptoDepositRepository
            .findAllByNetworkAndStatusIn(network, listOf(CryptoDepositStatus.CREDITED, CryptoDepositStatus.SWEEPING))
            .forEach { deposit ->
                try {
                    when {
                        deposit.status == CryptoDepositStatus.CREDITED && deposit.amountUsd < threshold -> Unit
                        deposit.sweepTxHash != null -> sweeper.pollSweep(deposit)
                        else -> sweeper.sweep(deposit)
                    }
                } catch (e: Exception) {
                    log.warn("Sweep of {} deposit {} failed: {}", network, deposit.id, e.message)
                }
            }
    }
}
