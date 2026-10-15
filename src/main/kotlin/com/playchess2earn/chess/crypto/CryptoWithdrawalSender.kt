package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.playchess2earn.chess.crypto.util.CryptoBase58
import com.playchess2earn.chess.crypto.util.CryptoErc20
import com.playchess2earn.chess.crypto.util.CryptoTrxSigner
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.HttpClientErrorException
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
 * The withdrawal a sender was handed is no longer APPROVED when its turn
 * comes, so nothing was claimed and nothing was sent (EG-581): an admin
 * rejected it after the processor listed it. Not a failed send, and nothing
 * is left to retry.
 */
class WithdrawalNoLongerApprovedException(
    id: Long,
) : IllegalStateException("Withdrawal $id is no longer approved; nothing was sent")

/**
 * Broadcasts an approved withdrawal from the hot wallet and reports its on-chain
 * outcome. Per network; the hot-wallet key comes from [CryptoSecretProvider].
 *
 * NOTE: like the sweep, this is only fully verifiable on a testnet run.
 */
interface CryptoWithdrawalSender {
    val network: CryptoNetwork

    /**
     * Puts [withdrawal] on the chain and returns it as recorded, PROCESSING with
     * its transaction.
     *
     * [withdrawal] is the copy the processor listed, and the row may have moved
     * on since (EG-581). The sender claims the row before anything leaves, and
     * throws, having sent nothing, when it is no longer APPROVED.
     */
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
            val txHash = Hash.sha3(signed)
            val now = Date.from(Instant.now())

            // Recorded before it leaves (EG-514): from here on the row names the
            // one transaction it may have put on the chain, whatever becomes of
            // the answer. Saving after the broadcast left a timed-out send
            // APPROVED, and the next tick paid it again on a new nonce.
            //
            // Recorded by a claim on the row as it is, not a save of the copy
            // the processor listed (EG-581): that save wrote over a reject that
            // had landed since, and the refunded money was sent. A row no longer
            // APPROVED is not claimed, and the throw hands the nonce back with
            // nothing sent.
            val claimed = cryptoWithdrawalRepository.claimForBroadcast(withdrawal.id!!, txHash, nonce.longValueExact(), signed, now, now)

            if (claimed == 0) throw WithdrawalNoLongerApprovedException(withdrawal.id!!)

            val recorded =
                withdrawal.copy(
                    status = CryptoWithdrawalStatus.PROCESSING,
                    txHash = txHash,
                    nonce = nonce.longValueExact(),
                    rawTx = signed,
                    submittedAt = now,
                    updatedAt = now,
                )

            broadcast(recorded, signed)
        }
    }

    /**
     * Sends [recorded]'s [signed] bytes.
     *
     * A refusal is the node's word that the transaction is not in its pool:
     * the claim is put back, the row APPROVED again, and the throw leaves the
     * nonce to the next send. No answer at all proves nothing either way: the
     * row stays PROCESSING with its bytes, the nonce stays taken, and [poll]
     * re-sends those same bytes while the node does not know the hash.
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
            cryptoWithdrawalRepository.putBackRefused(
                recorded.id!!,
                recorded.txHash!!,
                IllegalStateException("eth_sendRawTransaction failed: ${response.error.message}"),
                log,
            )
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
    private val log = LoggerFactory.getLogger(javaClass)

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
        val id = withdrawal.id!!
        val txId = transaction.get("txID").asText()
        val now = Date.from(Instant.now())

        // Claimed before it leaves (EG-581). It used to be broadcast first and
        // saved after, from the copy the processor listed: a reject that had
        // landed since was written over, and the refunded money was sent. A row
        // no longer APPROVED is not claimed, and nothing is broadcast for it.
        if (cryptoWithdrawalRepository.claimForBroadcast(id, txId, null, null, now, now) == 0) {
            throw WithdrawalNoLongerApprovedException(id)
        }

        when (val answer = broadcast(broadcastBody)) {
            TrxBroadcast.Accepted -> {}

            is TrxBroadcast.Refused -> {
                cryptoWithdrawalRepository.putBackRefused(
                    id,
                    txId,
                    IllegalStateException("TronGrid refused tx $txId: ${answer.reason}"),
                    log,
                )
            }

            is TrxBroadcast.Unclear -> {
                // No answer proves nothing either way, as on ETH (EG-514). Were
                // it put back to APPROVED, the next tick would sign a second
                // transaction while this one may be on its way. It stays
                // PROCESSING with its txID and its money held: the poll settles
                // it if it confirms, and otherwise only an admin, or a later
                // proof that the transaction is dead, moves it.
                log.warn(
                    "Withdrawal {}: no clear answer to the broadcast of tx {} ({}). It stays PROCESSING with its money held; " +
                        "only an admin, or a proof that the transaction is dead, moves it",
                    id,
                    txId,
                    answer.reason,
                )
            }
        }

        return withdrawal.copy(
            status = CryptoWithdrawalStatus.PROCESSING,
            txHash = txId,
            submittedAt = now,
            updatedAt = now,
        )
    }

    /**
     * What TronGrid made of the signed transaction.
     *
     * Only a refusal proves the transaction did not get into the node's pool:
     * an HTTP 4xx, an `Error` (the request did not read as a transaction), or
     * one of [REFUSED], the codes java-tron answers before it takes a
     * transaction or when its checks throw while taking it. TronGrid sends
     * those as HTTP 200, with `result` false or absent.
     *
     * Anything else proves nothing either way: no answer, a 5xx, a body that
     * does not read, neither a result nor an error, or a code the node may
     * answer once it holds the transaction. DUP_TRANSACTION_ERROR is the node
     * saying it has it already. NOT_ENOUGH_EFFECTIVE_CONNECTION is also what it
     * answers when it took the transaction and found no peer to relay it to.
     * OTHER_ERROR is its catch-all, which can come after it took it too.
     */
    private fun broadcast(body: ObjectNode): TrxBroadcast {
        val text =
            try {
                trxRestClient
                    .post()
                    .uri("/wallet/broadcasttransaction")
                    .body(body)
                    .retrieve()
                    .body(String::class.java)
            } catch (e: HttpClientErrorException) {
                return TrxBroadcast.Refused("HTTP ${e.statusCode.value()} ${e.responseBodyAsString}".trim())
            } catch (e: Exception) {
                return TrxBroadcast.Unclear(e.message ?: e.javaClass.simpleName)
            }

        val answer =
            try {
                text?.let { objectMapper.readTree(it) }
            } catch (e: JsonProcessingException) {
                null
            } ?: return TrxBroadcast.Unclear("an answer that does not read: $text")

        if (answer.path("result").asBoolean(false)) return TrxBroadcast.Accepted

        val error = answer.get("Error")

        if (error != null) return TrxBroadcast.Refused(error.asText())

        val code = answer.get("code")?.asText() ?: return TrxBroadcast.Unclear("neither a result nor an error: $text")
        val reason = "$code ${message(answer)}".trim()

        return if (code in REFUSED) TrxBroadcast.Refused(reason) else TrxBroadcast.Unclear(reason)
    }

    /** The node's message, which TronGrid hex-encodes; as it came when it is not hex. */
    private fun message(answer: JsonNode): String {
        val raw = answer.get("message")?.asText() ?: return ""

        return if (HEX.matches(raw)) String(Numeric.hexStringToByteArray(raw), Charsets.UTF_8) else raw
    }

    /** What a broadcast came to; see [broadcast]. */
    private sealed interface TrxBroadcast {
        data object Accepted : TrxBroadcast

        data class Refused(
            val reason: String,
        ) : TrxBroadcast

        data class Unclear(
            val reason: String,
        ) : TrxBroadcast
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

        /**
         * java-tron's answers that keep a transaction out of the node's pool:
         * turned away before the node took it (no peer, too busy), or refused
         * by the checks it runs while taking it.
         */
        private val REFUSED =
            setOf(
                "SIGERROR",
                "CONTRACT_VALIDATE_ERROR",
                "CONTRACT_EXE_ERROR",
                "BANDWITH_ERROR",
                "TAPOS_ERROR",
                "TOO_BIG_TRANSACTION_ERROR",
                "TRANSACTION_EXPIRATION_ERROR",
                "SERVER_BUSY",
                "NO_CONNECTION",
            )

        private val HEX = Regex("^(?:[0-9a-fA-F]{2})+$")
    }
}

/**
 * Puts back the claim on a transaction the node refused, the row APPROVED
 * again for the next tick, then throws [refusal].
 *
 * A put-back that fails rides along on [refusal] as a suppressed exception
 * instead of taking its place: the refusal is what the processor logs. The
 * row then stays PROCESSING, its money held, until an admin looks.
 */
private fun CryptoWithdrawalRepository.putBackRefused(
    id: Long,
    txHash: String,
    refusal: Exception,
    log: Logger,
): Nothing {
    try {
        if (releaseClaim(id, txHash, Date.from(Instant.now())) == 0) {
            log.warn("Withdrawal {}: tx {} was refused, and the row no longer holds that claim; left as it is", id, txHash)
        }
    } catch (e: Exception) {
        refusal.addSuppressed(e)
        log.error(
            "Withdrawal {}: tx {} was refused, and putting it back to APPROVED failed: {}. It stays PROCESSING with its money held " +
                "until an admin looks",
            id,
            txHash,
            e.message,
        )
    }

    throw refusal
}
