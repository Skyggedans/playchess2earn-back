package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.playchess2earn.chess.crypto.util.CryptoBase58
import com.playchess2earn.chess.crypto.util.CryptoErc20
import com.playchess2earn.chess.crypto.util.CryptoTrxSigner
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.web3j.crypto.Credentials
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.RawTransaction
import org.web3j.crypto.TransactionEncoder
import org.web3j.protocol.Web3j
import org.web3j.utils.Numeric
import java.math.BigInteger
import java.time.Instant
import java.util.Date

/**
 * Outcome of polling a broadcast withdrawal. PENDING must be returned whenever
 * the tx might still confirm. DEAD means it never can: another transaction took
 * its nonce (EG-514).
 */
enum class WithdrawalSendResult { SUCCESS, FAILED, PENDING, DEAD }

/**
 * Broadcasts an approved withdrawal from the hot wallet and reports its on-chain
 * outcome. Per network; the hot-wallet key comes from [CryptoSecretProvider].
 *
 * NOTE: like the sweep, this is only fully verifiable on a testnet run.
 */
interface CryptoWithdrawalSender {
    val network: CryptoNetwork

    /** Puts [withdrawal] on the chain and returns it as recorded, PROCESSING with its transaction. */
    fun send(withdrawal: CryptoWithdrawal): CryptoWithdrawal

    fun poll(withdrawal: CryptoWithdrawal): WithdrawalSendResult
}

@Component
class CryptoEthWithdrawalSender(
    private val ethWeb3j: Web3j,
    private val cryptoProperties: CryptoProperties,
    private val cryptoSecretProvider: CryptoSecretProvider,
    private val cryptoNonceManager: CryptoNonceManager,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
) : CryptoWithdrawalSender {
    override val network = CryptoNetwork.ETH

    override fun send(withdrawal: CryptoWithdrawal): CryptoWithdrawal {
        val config = cryptoProperties.networks.eth
        val spec = config.tokens.spec(withdrawal.token)
        val hotCredentials = Credentials.create(cryptoSecretProvider.hotWalletPrivateKey(network))
        val rawAmount = withdrawal.netAmount.movePointRight(spec.decimals).toBigInteger()
        val data = CryptoErc20.transferData(withdrawal.toAddress, rawAmount)
        val gasPrice = ethWeb3j.ethGasPrice().send().gasPrice

        val txHash =
            cryptoNonceManager.withNextNonce(hotCredentials.address) { nonce ->
                val rawTx =
                    RawTransaction.createTransaction(
                        nonce,
                        gasPrice,
                        BigInteger.valueOf(GAS_LIMIT),
                        spec.contractAddress,
                        data,
                    )
                val signed = TransactionEncoder.signMessage(rawTx, config.chainId, hotCredentials)
                val response = ethWeb3j.ethSendRawTransaction(Numeric.toHexString(signed)).send()

                if (response.hasError()) {
                    throw IllegalStateException("eth_sendRawTransaction failed: ${response.error.message}")
                }

                response.transactionHash
            }

        return cryptoWithdrawalRepository.save(
            withdrawal.copy(
                status = CryptoWithdrawalStatus.PROCESSING,
                txHash = txHash,
                submittedAt = Date.from(Instant.now()),
            ),
        )
    }

    override fun poll(withdrawal: CryptoWithdrawal): WithdrawalSendResult {
        val txHash = withdrawal.txHash ?: return WithdrawalSendResult.PENDING
        val receipt = ethWeb3j.ethGetTransactionReceipt(txHash).send().transactionReceipt

        // Missing receipt => still pending: NEVER fail-and-refund a tx that could
        // still confirm (double-pay). A stuck tx is handled by replace-by-fee (TODO).
        if (receipt.isEmpty) return WithdrawalSendResult.PENDING

        return if (receipt.get().isStatusOK) WithdrawalSendResult.SUCCESS else WithdrawalSendResult.FAILED
    }

    companion object {
        private const val GAS_LIMIT = 100_000L
    }
}

@Component
class CryptoTrxWithdrawalSender(
    private val trxRestClient: RestClient,
    private val cryptoProperties: CryptoProperties,
    private val cryptoSecretProvider: CryptoSecretProvider,
    private val objectMapper: ObjectMapper,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
) : CryptoWithdrawalSender {
    override val network = CryptoNetwork.TRX

    override fun send(withdrawal: CryptoWithdrawal): CryptoWithdrawal {
        val config = cryptoProperties.networks.trx
        val spec = config.tokens.spec(withdrawal.token)
        val rawAmount = withdrawal.netAmount.movePointRight(spec.decimals).toBigInteger()
        val parameter = CryptoTrxSigner.encodeTransferParameter(toHex41(withdrawal.toAddress), rawAmount)

        val triggerBody =
            mapOf(
                "owner_address" to toHex41(config.hotWalletAddress),
                "contract_address" to toHex41(spec.contractAddress),
                "function_selector" to "transfer(address,uint256)",
                "parameter" to parameter,
                "fee_limit" to FEE_LIMIT_SUN,
                "call_value" to 0,
                "visible" to false,
            )

        val trigger =
            trxRestClient
                .post()
                .uri("/wallet/triggersmartcontract")
                .body(triggerBody)
                .retrieve()
                .body(JsonNode::class.java)
        val transaction =
            trigger?.get("transaction") as? ObjectNode
                ?: throw IllegalStateException("triggersmartcontract returned no transaction: $trigger")

        val keyPair = ECKeyPair.create(Numeric.toBigInt(cryptoSecretProvider.hotWalletPrivateKey(network)))
        val signature = CryptoTrxSigner.sign(transaction.get("raw_data_hex").asText(), keyPair)

        val broadcastBody =
            transaction.deepCopy().apply {
                set<JsonNode>("signature", objectMapper.createArrayNode().add(signature))
                put("visible", false)
            }
        trxRestClient
            .post()
            .uri("/wallet/broadcasttransaction")
            .body(broadcastBody)
            .retrieve()
            .body(JsonNode::class.java)

        return cryptoWithdrawalRepository.save(
            withdrawal.copy(
                status = CryptoWithdrawalStatus.PROCESSING,
                txHash = transaction.get("txID").asText(),
                submittedAt = Date.from(Instant.now()),
            ),
        )
    }

    override fun poll(withdrawal: CryptoWithdrawal): WithdrawalSendResult {
        val txId = withdrawal.txHash ?: return WithdrawalSendResult.PENDING

        val info =
            trxRestClient
                .post()
                .uri("/wallet/gettransactioninfobyid")
                .body(mapOf("value" to txId))
                .retrieve()
                .body(JsonNode::class.java)
        val result = info?.get("receipt")?.get("result")?.asText()

        return when {
            result == "SUCCESS" -> WithdrawalSendResult.SUCCESS
            result != null -> WithdrawalSendResult.FAILED
            else -> WithdrawalSendResult.PENDING
        }
    }

    private fun toHex41(address: String): String =
        if (address.startsWith("T")) {
            Numeric.toHexStringNoPrefix(CryptoBase58.decodeChecked(address))
        } else {
            address.removePrefix("0x")
        }

    companion object {
        private const val FEE_LIMIT_SUN = 15_000_000L
    }
}
