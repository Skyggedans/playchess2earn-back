package com.playchess2earn.chess.crypto

import java.net.URI

/**
 * The chain settings a [CryptoNetworkMode] must agree with (EG-851).
 *
 * Pure, so every rule is a unit test: [CryptoNetworkModeGuard] runs it at boot
 * and refuses to start on any violation. A network's own settings are judged
 * only while that network is enabled, and with both off nothing is asked at
 * all — a deployment without crypto boots exactly as before.
 */
object CryptoNetworkModeCheck {
    /** The only TronGrid host that carries real TRON. */
    const val TRON_MAINNET_HOST = "api.trongrid.io"

    /** Ethereum mainnet's chain id. */
    const val ETH_MAINNET_CHAIN_ID = 1L

    /** Every way [crypto] contradicts its mode, each naming the setting to fix; empty when consistent. */
    fun violations(
        crypto: CryptoProperties,
        testCreditsEnabled: Boolean,
    ): List<String> {
        if (!crypto.anyNetworkEnabled()) return emptyList()

        val mode =
            crypto.networkMode
                ?: return listOf("CRYPTO_NETWORK_MODE must be TESTNET or MAINNET while a crypto network is enabled")
        val eth = crypto.networks.eth
        val trx = crypto.networks.trx
        val trxOnMainnet = tronHost(trx.apiUrl) == TRON_MAINNET_HOST

        return when (mode) {
            CryptoNetworkMode.MAINNET ->
                listOfNotNull(
                    "ETH_CHAIN_ID must be 1 on MAINNET, not ${eth.chainId}".takeIf { eth.enabled && eth.chainId != ETH_MAINNET_CHAIN_ID },
                    "TRX_API_URL must be on $TRON_MAINNET_HOST on MAINNET, not ${trx.apiUrl}".takeIf { trx.enabled && !trxOnMainnet },
                    "MONEY_TEST_CREDITS_ENABLED must be false on MAINNET".takeIf { testCreditsEnabled },
                    secondSource("ETH_VERIFY_RPC_URL", eth.verifyUrl, eth.rpcUrl).takeIf { eth.enabled },
                    secondSource("TRX_VERIFY_API_URL", trx.verifyUrl, trx.apiUrl).takeIf { trx.enabled },
                ).filterNot { it.isEmpty() }

            CryptoNetworkMode.TESTNET ->
                listOfNotNull(
                    "ETH_CHAIN_ID must be a testnet chain on TESTNET, not mainnet's 1".takeIf {
                        eth.enabled && eth.chainId == ETH_MAINNET_CHAIN_ID
                    },
                    "TRX_API_URL must not be the mainnet $TRON_MAINNET_HOST on TESTNET".takeIf { trx.enabled && trxOnMainnet },
                )
        }
    }

    /**
     * A deposit is credited on MAINNET only once a second operator's node says
     * the same (EG-860). Empty when [verifyUrl] is a host other than [primaryUrl]'s.
     */
    private fun secondSource(
        name: String,
        verifyUrl: String,
        primaryUrl: String,
    ): String {
        val host = tronHost(verifyUrl) ?: return "$name must name a second chain node on MAINNET, another operator than the first"

        return if (host == tronHost(primaryUrl)) "$name must be another host than the first node's ($host) on MAINNET" else ""
    }

    private fun tronHost(apiUrl: String): String? = runCatching { URI(apiUrl.trim()).host?.lowercase() }.getOrNull()
}

/** Whether either chain is switched on — the only case a network mode is asked for. */
fun CryptoProperties.anyNetworkEnabled(): Boolean = networks.eth.enabled || networks.trx.enabled
