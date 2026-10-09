package com.playchess2earn.chess.crypto.config

import com.playchess2earn.chess.crypto.CryptoProperties
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.client.RestClient
import org.web3j.protocol.Web3j
import org.web3j.protocol.http.HttpService


/**
 * Blockchain client beans. Both are cheap to build and connect nothing at
 * startup, so a blank dev endpoint is fine — they fail only on first real call,
 * which never happens while a network is disabled.
 */
@Configuration
class Web3Config(
    private val cryptoProperties: CryptoProperties,
) {
    /** JSON-RPC client for Ethereum: blocks, logs, balances, sending transactions. */
    @Bean
    fun ethWeb3j(): Web3j {
        val rpcUrl = cryptoProperties.networks.eth.rpcUrl.ifBlank { HttpService.DEFAULT_URL }

        return Web3j.build(HttpService(rpcUrl))
    }

    /**
     * TronGrid REST client; sends the TRON-PRO-API-KEY header when one is configured.
     *
     * The request factory is the one Boot would pick, with
     * [CryptoProperties.Network.requestTimeout] as its connect and read
     * timeout. Boot's own sets no read timeout, and every caller is a
     * scheduled job under a cluster lock: a node that took the connection and
     * never answered held both for good (EG-520).
     */
    @Bean
    fun trxRestClient(builder: RestClient.Builder): RestClient {
        val trx = cryptoProperties.networks.trx

        builder.baseUrl(trx.apiUrl.ifBlank { DEFAULT_TRONGRID_URL })
        builder.requestFactory(
            ClientHttpRequestFactoryBuilder.detect().build(
                ClientHttpRequestFactorySettings
                    .defaults()
                    .withConnectTimeout(trx.requestTimeout)
                    .withReadTimeout(trx.requestTimeout),
            ),
        )

        if (trx.apiKey.isNotBlank()) {
            builder.defaultHeader("TRON-PRO-API-KEY", trx.apiKey)
        }

        return builder.build()
    }

    companion object {
        private const val DEFAULT_TRONGRID_URL = "https://api.trongrid.io"
    }
}
