package com.playchess2earn.chess.crypto.health

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoProperties
import com.playchess2earn.chess.crypto.CryptoSyncStateRepository
import org.springframework.boot.actuate.health.Health
import org.springframework.boot.actuate.health.HealthIndicator
import org.springframework.stereotype.Component


/**
 * Reports how far each enabled network's deposit monitor is behind the chain
 * head. Reads only the DB (`latest_known_block − last_processed_block` from
 * crypto_sync_state) — never an RPC call on the probe path — so an RPC hiccup
 * can't flap health. Goes DOWN only when a monitor is catastrophically behind (a
 * hard multiple of the configured warn threshold), and must be kept out of the
 * liveness/readiness groups (Boot's default) so it can't kill pods.
 */
@Component("cryptoSyncLag")
class CryptoSyncLagHealthIndicator(
    private val cryptoSyncStateRepository: CryptoSyncStateRepository,
    private val cryptoProperties: CryptoProperties,
) : HealthIndicator {
    override fun health(): Health {
        val details = mutableMapOf<String, Any>()
        var down = false

        CryptoNetwork.entries.forEach { network ->
            val config = cryptoProperties.network(network)

            if (!config.enabled) return@forEach

            val state = cryptoSyncStateRepository.findByNetwork(network)

            if (state == null) {
                details["${network.name}.state"] = "uninitialised"
                return@forEach
            }

            val lag = state.latestKnownBlock - state.lastProcessedBlock
            details["${network.name}.lag"] = lag

            if (lag > config.syncLagBlocksWarn * DOWN_MULTIPLIER) down = true
        }

        return (if (down) Health.down() else Health.up()).withDetails(details).build()
    }

    companion object {
        private const val DOWN_MULTIPLIER = 4
    }
}
