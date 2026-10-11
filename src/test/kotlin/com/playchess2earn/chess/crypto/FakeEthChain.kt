package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import org.web3j.crypto.Credentials
import org.web3j.crypto.Hash
import org.web3j.crypto.RawTransaction
import org.web3j.crypto.SignedRawTransaction
import org.web3j.crypto.TransactionDecoder
import org.web3j.crypto.TransactionEncoder
import org.web3j.protocol.Service
import org.web3j.protocol.Web3j
import org.web3j.utils.Numeric
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.time.Duration
import java.util.TreeMap

/**
 * An Ethereum node in memory, behind web3j's own client (EG-514).
 *
 * Requests arrive as the JSON-RPC a node receives and go back as the JSON it
 * answers, so a test runs the request and response classes production runs.
 * Only the calls the crypto module makes are answered.
 *
 * Each sender has a pool keyed by nonce, with geth's rules: a nonce below the
 * mined count is "nonce too low"; a second transaction on a pooled nonce
 * replaces the first only at a 10 % higher gas price. [mine] puts every
 * sender's run of consecutive pooled nonces into one new block; nothing is
 * mined by itself.
 */
class FakeEthChain : Service(false) {
    val web3j: Web3j = Web3j.build(this)

    @Volatile var gasPrice: BigInteger = BigInteger.valueOf(1_000_000_000L)

    /** Answers eth_getTransactionCount(pending) instead of the pool: a node behind a load balancer that lags. */
    @Volatile var pendingCount: ((String) -> BigInteger)? = null

    /** A pause before every answer, which widens the window a missing lock leaves open. */
    @Volatile var latency: Duration = Duration.ZERO

    /** Called with each transaction as it reaches the node, before the node decides on it. */
    @Volatile var onArrival: (Tx) -> Unit = {}

    /** Answers eth_call: the token balance the sweep reads. */
    @Volatile var tokenBalance: BigInteger = BigInteger.ZERO

    /** What becomes of the next eth_sendRawTransaction; reset to [Broadcast.ANSWERED] once used. */
    @Volatile var nextBroadcast: Broadcast = Broadcast.ANSWERED

    enum class Broadcast {
        /** The node decides and answers. */
        ANSWERED,

        /** The node pools it, and the answer is lost on the way back. */
        POOLED_NO_ANSWER,

        /** It never reaches the node, and nothing answers. */
        LOST,

        /** The node refuses it with a JSON-RPC error. */
        REFUSED,
    }

    data class Tx(
        val hash: String,
        val from: String,
        val nonce: BigInteger,
        val to: String,
        val value: BigInteger,
        val data: String,
        val gasPrice: BigInteger,
        val raw: String,
    )

    private class Mined(
        val tx: Tx,
        val block: Long,
        val ok: Boolean,
    )

    private val mapper = ObjectMapper()
    private val json = JsonNodeFactory.instance
    private val pools = mutableMapOf<String, TreeMap<BigInteger, Tx>>()
    private val mined = mutableMapOf<String, Mined>()
    private val counts = mutableMapOf<String, BigInteger>()
    private val countsAtBlock = mutableListOf<Map<String, BigInteger>>(emptyMap())
    private val reverting = mutableSetOf<String>()
    private val held = mutableSetOf<String>()
    private val arrivals = mutableListOf<Tx>()

    @Volatile var head: Long = 0
        private set

    /** Every transaction that reached the node, in order, whatever became of it. */
    val received: List<Tx> get() = synchronized(this) { arrivals.toList() }

    /** Mines every sender's consecutive pooled nonces into one new block. */
    @Synchronized
    fun mine(): List<Tx> {
        head++

        val block = mutableListOf<Tx>()

        pools.forEach { (from, pool) ->
            while (true) {
                if (pool[count(from)]?.hash in held) break

                val tx = pool.remove(count(from)) ?: break

                mined[tx.hash] = Mined(tx, head, tx.hash !in reverting)
                counts[from] = count(from) + BigInteger.ONE
                block += tx
            }

            pool.headMap(count(from)).clear()
        }
        countsAtBlock += counts.toMap()

        return block
    }

    /** Mines [blocks] empty blocks on top. */
    @Synchronized
    fun mineEmpty(blocks: Int) = repeat(blocks) { mine() }

    /** Evicts a pooled transaction, as a full pool does to an underpriced one. */
    @Synchronized
    fun drop(hash: String) = pools.values.forEach { pool -> pool.values.removeIf { it.hash == hash } }

    /** Keeps a pooled transaction out of every block, as miners do with an underpriced one. */
    @Synchronized
    fun hold(hash: String) {
        held += hash
    }

    /** Mines [hash] with a failed status (a reverted token transfer). */
    @Synchronized
    fun revertWhenMined(hash: String) {
        reverting += hash
    }

    @Synchronized
    fun isPooled(hash: String): Boolean = pools.values.any { pool -> pool.values.any { it.hash == hash } }

    @Synchronized
    fun minedTransactions(): List<Tx> = mined.values.sortedBy { it.block }.map { it.tx }

    /** Signs a transaction from [credentials] at [nonce] and broadcasts it, as another sender on the same wallet would. */
    fun sendFrom(
        credentials: Credentials,
        nonce: BigInteger,
        to: String = "0x000000000000000000000000000000000000dead",
        gasPrice: BigInteger = this.gasPrice,
    ): String {
        val raw =
            RawTransaction.createEtherTransaction(nonce, gasPrice, BigInteger.valueOf(21_000), to, BigInteger.ONE)
        val signed = Numeric.toHexString(TransactionEncoder.signMessage(raw, CHAIN_ID, credentials))
        val response = web3j.ethSendRawTransaction(signed).send()

        check(!response.hasError()) { response.error.message }

        return response.transactionHash
    }

    override fun performIO(payload: String): InputStream {
        if (!latency.isZero) Thread.sleep(latency.toMillis())

        val request = mapper.readTree(payload)
        val params = request["params"]
        val reply = json.objectNode().put("jsonrpc", "2.0").set<ObjectNode>("id", request["id"])

        val answer: Answer =
            if (request["method"].asText() == "eth_sendRawTransaction") {
                broadcast(params[0].asText())
            } else {
                synchronized(this) { Answer.Result(answer(request["method"].asText(), params)) }
            }

        when (answer) {
            is Answer.Result -> reply.set<ObjectNode>("result", answer.value)
            is Answer.Error -> reply.set<ObjectNode>("error", json.objectNode().put("code", -32000).put("message", answer.message))
        }

        return ByteArrayInputStream(mapper.writeValueAsBytes(reply))
    }

    override fun close() = Unit

    private sealed interface Answer {
        data class Result(
            val value: JsonNode,
        ) : Answer

        data class Error(
            val message: String,
        ) : Answer
    }

    private fun answer(
        method: String,
        params: JsonNode,
    ): JsonNode =
        when (method) {
            "eth_gasPrice" -> quantity(gasPrice)
            "eth_blockNumber" -> quantity(BigInteger.valueOf(head))
            "eth_getTransactionCount" -> quantity(transactionCount(params[0].asText().lowercase(), params[1].asText()))
            "eth_getBalance" -> quantity(BigInteger.ZERO)
            "eth_call" -> json.textNode(Numeric.toHexStringWithPrefixZeroPadded(tokenBalance, 64))
            "eth_getTransactionReceipt" -> receipt(params[0].asText())
            "eth_getTransactionByHash" -> transaction(params[0].asText())
            else -> error("FakeEthChain does not answer $method")
        }

    private fun transactionCount(
        address: String,
        block: String,
    ): BigInteger =
        when (block) {
            "pending" -> {
                pendingCount?.invoke(address) ?: pending(address)
            }

            "latest" -> {
                count(address)
            }

            "earliest" -> {
                BigInteger.ZERO
            }

            else -> {
                val number = Numeric.decodeQuantity(block).toInt()

                countsAtBlock[minOf(number, countsAtBlock.size - 1)][address] ?: BigInteger.ZERO
            }
        }

    private fun pending(address: String): BigInteger {
        val pool = pools[address] ?: return count(address)
        var next = count(address)

        while (pool.containsKey(next)) next += BigInteger.ONE

        return next
    }

    private fun broadcast(raw: String): Answer {
        val fate = nextBroadcast.also { nextBroadcast = Broadcast.ANSWERED }

        if (fate == Broadcast.LOST) throw IOException("connection reset before the node read the request")

        val decoded = TransactionDecoder.decode(raw) as SignedRawTransaction
        val tx =
            Tx(
                hash = Hash.sha3(raw),
                from = decoded.from.lowercase(),
                nonce = decoded.nonce,
                to = decoded.to.lowercase(),
                value = decoded.value,
                data = Numeric.prependHexPrefix(decoded.data ?: ""),
                gasPrice = decoded.gasPrice,
                raw = raw,
            )

        onArrival(tx)

        val answer =
            synchronized(this) {
                arrivals += tx

                if (fate == Broadcast.REFUSED) {
                    Answer.Error("insufficient funds for gas * price + value")
                } else {
                    pool(tx)
                }
            }

        if (fate == Broadcast.POOLED_NO_ANSWER) throw IOException("read timed out")

        return answer
    }

    private fun pool(tx: Tx): Answer {
        if (tx.nonce < count(tx.from)) return Answer.Error("nonce too low")

        val pool = pools.getOrPut(tx.from) { TreeMap() }
        val pooled = pool[tx.nonce]

        if (pooled != null) {
            if (pooled.hash == tx.hash) return Answer.Error("already known")

            if (tx.gasPrice * BigInteger.TEN < pooled.gasPrice * BigInteger.valueOf(11)) {
                return Answer.Error("replacement transaction underpriced")
            }
        }

        pool[tx.nonce] = tx

        return Answer.Result(json.textNode(tx.hash))
    }

    private fun receipt(hash: String): JsonNode {
        val entry = mined[hash] ?: return json.nullNode()

        return json
            .objectNode()
            .put("transactionHash", hash)
            .put("transactionIndex", "0x0")
            .put("blockHash", blockHash(entry.block))
            .put("blockNumber", quantity(BigInteger.valueOf(entry.block)).asText())
            .put("from", entry.tx.from)
            .put("to", entry.tx.to)
            .put("cumulativeGasUsed", "0x5208")
            .put("gasUsed", "0x5208")
            .put("status", if (entry.ok) "0x1" else "0x0")
            .put("logsBloom", "0x" + "0".repeat(512))
            .also { it.putArray("logs") }
    }

    private fun transaction(hash: String): JsonNode {
        val entry = mined[hash]
        val tx = entry?.tx ?: pools.values.firstNotNullOfOrNull { pool -> pool.values.firstOrNull { it.hash == hash } }

        if (tx == null) return json.nullNode()

        return json
            .objectNode()
            .put("hash", tx.hash)
            .put("nonce", quantity(tx.nonce).asText())
            .put("from", tx.from)
            .put("to", tx.to)
            .put("value", quantity(tx.value).asText())
            .put("gasPrice", quantity(tx.gasPrice).asText())
            .put("gas", "0x186a0")
            .put("input", tx.data)
            .put("blockHash", entry?.let { blockHash(it.block) })
            .put("blockNumber", entry?.let { quantity(BigInteger.valueOf(it.block)).asText() })
            .put("transactionIndex", entry?.let { "0x0" })
    }

    private fun count(address: String): BigInteger = counts[address] ?: BigInteger.ZERO

    private fun quantity(value: BigInteger): JsonNode = json.textNode(Numeric.encodeQuantity(value))

    private fun blockHash(block: Long): String = Numeric.toHexStringWithPrefixZeroPadded(BigInteger.valueOf(block), 64)

    companion object {
        /** Anvil's chain id: the signatures are EIP-155, as production's are. */
        const val CHAIN_ID = 31337L
    }
}
