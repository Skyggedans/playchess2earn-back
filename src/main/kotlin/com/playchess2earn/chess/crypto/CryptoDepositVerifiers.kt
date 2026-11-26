package com.playchess2earn.chess.crypto

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.web3j.protocol.Web3j
import org.web3j.protocol.http.HttpService

/** The token's contract and decimals on [network]'s config, or null for a token switched off there. */
private fun CryptoProperties.Network.spec(token: CryptoToken): CryptoProperties.TokenSpec? =
    when (token) {
        CryptoToken.USDT -> tokens.usdt
        CryptoToken.USDC -> tokens.usdc
    }.takeIf { it.contractAddress.isNotBlank() }

/**
 * Asks a second Ethereum node, ETH_VERIFY_RPC_URL, for the deposit's receipt
 * and its own chain head (EG-860). Another operator than ETH_RPC_URL's: the
 * point is that one provider being wrong cannot credit a deposit.
 */
@Component
@ConditionalOnExpression("!'\${crypto.networks.eth.verify-url:}'.isBlank()")
class CryptoEthDepositVerifier(
    private val cryptoProperties: CryptoProperties,
) : CryptoDepositVerifier {
    private val log = LoggerFactory.getLogger(javaClass)

    override val network = CryptoNetwork.ETH

    private val web3j: Web3j by lazy {
        val eth = cryptoProperties.networks.eth
        val client =
            HttpService
                .getOkHttpClientBuilder()
                .connectTimeout(eth.requestTimeout)
                .readTimeout(eth.requestTimeout)
                .writeTimeout(eth.requestTimeout)
                .callTimeout(eth.requestTimeout)
                .build()

        Web3j.build(HttpService(eth.verifyUrl.trim(), client))
    }

    override fun verify(deposit: CryptoDeposit): CryptoDepositVerdict {
        val eth = cryptoProperties.networks.eth
        val spec = eth.spec(deposit.token) ?: return CryptoDepositVerdict.MISMATCH

        return try {
            val receipt = web3j.ethGetTransactionReceipt(deposit.txHash).send().transactionReceipt.orElse(null)
            val head = web3j.ethBlockNumber().send().blockNumber.toLong()

            EthDepositEvidence.judge(receipt, head, deposit, spec.contractAddress, spec.decimals, eth.confirmationsRequired)
        } catch (e: Exception) {
            log.warn("ETH second source did not answer for deposit {}: {}", deposit.id, e.message)
            CryptoDepositVerdict.UNAVAILABLE
        }
    }
}

/**
 * Asks a second TRON node's solidity API, TRX_VERIFY_API_URL, for the
 * deposit's transaction (EG-860): another operator than TronGrid, which the
 * deposit monitor reads.
 */
@Component
@ConditionalOnExpression("!'\${crypto.networks.trx.verify-url:}'.isBlank()")
class CryptoTrxDepositVerifier(
    private val cryptoProperties: CryptoProperties,
    builder: RestClient.Builder,
) : CryptoDepositVerifier {
    private val log = LoggerFactory.getLogger(javaClass)

    override val network = CryptoNetwork.TRX

    private val client: RestClient =
        cryptoProperties.networks.trx.let { trx ->
            builder
                .clone()
                .baseUrl(trx.verifyUrl.trim())
                .requestFactory(
                    ClientHttpRequestFactoryBuilder.detect().build(
                        ClientHttpRequestFactorySettings
                            .defaults()
                            .withConnectTimeout(trx.requestTimeout)
                            .withReadTimeout(trx.requestTimeout),
                    ),
                ).build()
        }

    override fun verify(deposit: CryptoDeposit): CryptoDepositVerdict {
        val spec = cryptoProperties.networks.trx.spec(deposit.token) ?: return CryptoDepositVerdict.MISMATCH

        return try {
            val info =
                client
                    .post()
                    .uri("/walletsolidity/gettransactioninfobyid")
                    .body(mapOf("value" to deposit.txHash))
                    .retrieve()
                    .body(TrxTransactionInfo::class.java)

            TrxDepositEvidence.judge(info, deposit, spec.contractAddress, spec.decimals)
        } catch (e: Exception) {
            log.warn("TRX second source did not answer for deposit {}: {}", deposit.id, e.message)
            CryptoDepositVerdict.UNAVAILABLE
        }
    }
}
