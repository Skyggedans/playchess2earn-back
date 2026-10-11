package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.playchess2earn.chess.crypto.util.CryptoBase58
import com.playchess2earn.chess.crypto.util.CryptoErc20
import com.playchess2earn.chess.crypto.util.CryptoTrxSigner
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.web3j.crypto.Credentials
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Hash
import org.web3j.crypto.RawTransaction
import org.web3j.crypto.TransactionEncoder
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameter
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
    private val log = LoggerFactory.getLogger(javaClass)

    override val network = CryptoNetwork.ETH

    override fun send(withdrawal: CryptoWithdrawal): CryptoWithdrawal {
        val config = cryptoProperties.networks.eth
        val spec = config.tokens.spec(withdrawal.token)
        val hotCredentials = Credentials.create(cryptoSecretProvider.hotWalletPrivateKey(network))
        val rawAmount = withdrawal.netAmount.movePointRight(spec.decimals).toBigInteger()
        val data = CryptoErc20.transferData(withdrawal.toAddress, rawAmount)
        val gasPrice = ethWeb3j.ethGasPrice().send().gasPrice

        return cryptoNonceManager.withNextNonce(hotCredentials.address) { nonce ->
            val rawTx =
                RawTransaction.createTransaction(
                    nonce,
                    gasPrice,
                    BigInteger.valueOf(GAS_LIMIT),
                    spec.contractAddress,
                    data,
                )
            val signed = Numeric.toHexString(TransactionEncoder.signMessage(rawTx, config.chainId, hotCredentials))

            // Recorded before it leaves (EG-514): from here on the row names the
            // one transaction it may have put on the chain, whatever becomes of
            // the answer. Saving after the broadcast left a timed-out send
            // APPROVED, and the next tick paid it again on a new nonce.
            val recorded =
                cryptoWithdrawalRepository.save(
                    withdrawal.copy(
                        status = CryptoWithdrawalStatus.PROCESSING,
                        txHash = Hash.sha3(signed),
                        nonce = nonce.longValueExact(),
                        rawTx = signed,
                        submittedAt = Date.from(Instant.now()),
                    ),
                )

            broadcast(recorded, signed)
        }
    }

    /**
     * Sends [recorded]'s [signed] bytes.
     *
     * A refusal is the node's word that the transaction is not in its pool:
     * the row goes back to APPROVED, and the throw leaves the nonce to the next
     * send. No answer at all proves nothing either way: the row stays
     * PROCESSING with its bytes, the nonce stays taken, and [poll] re-sends
     * those same bytes while the node does not know the hash.
     */
    private fun broadcast(
        recorded: CryptoWithdrawal,
        signed: String,
    ): CryptoWithdrawal {
        val response =
            try {
                ethWeb3j.ethSendRawTransaction(signed).send()
            } catch (e: Exception) {
                log.warn(
                    "Withdrawal {}: no answer to the broadcast of tx {} (nonce {}): {}. It stays PROCESSING; " +
                        "the poll re-sends the same bytes if the node does not have them",
                    recorded.id,
                    recorded.txHash,
                    recorded.nonce,
                    e.message,
                )

                return recorded
            }

        if (response.hasError() && !isAlreadyKnown(response.error.message)) {
            cryptoWithdrawalRepository.save(
                recorded.copy(
                    status = CryptoWithdrawalStatus.APPROVED,
                    txHash = null,
                    nonce = null,
                    rawTx = null,
                    submittedAt = null,
                ),
            )

            throw IllegalStateException("eth_sendRawTransaction failed: ${response.error.message}")
        }

        return recorded
    }

    /**
     * A receipt settles it. Without one, the transaction is DEAD only on proof
     * that it can never be mined (EG-514): its nonce was taken by a transaction
     * mined [CryptoProperties.Network.confirmationsRequired] blocks deep, and
     * still no receipt names its hash and the node does not know it. Short of
     * that proof it is PENDING, however old: NEVER fail-and-refund, or send
     * again, a tx that could still confirm (double-pay).
     *
     * A transaction the node no longer knows, on a nonce still free, was lost
     * on the way or dropped from the pool. It is sent again: the same bytes,
     * so the same transaction, never a second one. A stuck but known tx is
     * still for replace-by-fee (TODO).
     */
    override fun poll(withdrawal: CryptoWithdrawal): WithdrawalSendResult {
        val txHash = withdrawal.txHash ?: return WithdrawalSendResult.PENDING
        val nonce = withdrawal.nonce

        // Counted before the receipt is read: had this very transaction taken
        // the nonce, its receipt was there before the count saw it.
        val settled = if (nonce == null) null else settledCount()
        val receipt = ethWeb3j.ethGetTransactionReceipt(txHash).send().transactionReceipt

        if (receipt.isPresent) {
            return if (receipt.get().isStatusOK) WithdrawalSendResult.SUCCESS else WithdrawalSendResult.FAILED
        }

        // Sent before EG-514 recorded the nonce: nothing can prove it dead.
        if (nonce == null || settled == null) return WithdrawalSendResult.PENDING

        val known =
            ethWeb3j
                .ethGetTransactionByHash(txHash)
                .send()
                .transaction.isPresent

        if (known) return WithdrawalSendResult.PENDING

        if (settled > BigInteger.valueOf(nonce)) return WithdrawalSendResult.DEAD

        withdrawal.rawTx?.let { rebroadcast(withdrawal, it) }

        return WithdrawalSendResult.PENDING
    }

    /** How many of the hot wallet's transactions are mined at least confirmationsRequired blocks deep. */
    private fun settledCount(): BigInteger {
        val head = ethWeb3j.ethBlockNumber().send().blockNumber
        val depth = cryptoProperties.networks.eth.confirmationsRequired
        val block = (head - BigInteger.valueOf(depth.toLong())).max(BigInteger.ZERO)
        val hot = Credentials.create(cryptoSecretProvider.hotWalletPrivateKey(network)).address

        return ethWeb3j
            .ethGetTransactionCount(hot, DefaultBlockParameter.valueOf(block))
            .send()
            .transactionCount
    }

    private fun rebroadcast(
        withdrawal: CryptoWithdrawal,
        signed: String,
    ) {
        val response =
            try {
                ethWeb3j.ethSendRawTransaction(signed).send()
            } catch (e: Exception) {
                log.warn("Withdrawal {}: re-sending tx {} had no answer: {}", withdrawal.id, withdrawal.txHash, e.message)

                return
            }

        if (response.hasError() && !isAlreadyKnown(response.error.message)) {
            log.warn(
                "Withdrawal {}: the node does not know tx {} (nonce {}) and refused it again: {}",
                withdrawal.id,
                withdrawal.txHash,
                withdrawal.nonce,
                response.error.message,
            )
        } else {
            log.warn(
                "Withdrawal {}: the node did not know tx {} (nonce {}); re-sent the same bytes",
                withdrawal.id,
                withdrawal.txHash,
                withdrawal.nonce,
            )
        }
    }

    companion object {
        private const val GAS_LIMIT = 100_000L

        /** The node already holds these exact bytes: the transaction is in its pool. */
        private fun isAlreadyKnown(message: String?): Boolean = message != null && KNOWN.any { message.contains(it, ignoreCase = true) }

        private val KNOWN = listOf("already known", "known transaction", "alreadyknown")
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
