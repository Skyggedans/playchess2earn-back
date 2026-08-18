package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxEventsResponse(
    val data: List<TrxEvent> = emptyList(),
    val meta: TrxMeta? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxEvent(
    @param:JsonProperty("transaction_id") val transactionId: String? = null,
    @param:JsonProperty("block_number") val blockNumber: Long? = null,
    @param:JsonProperty("event_index") val eventIndex: Int? = null,
    val result: Map<String, String>? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxMeta(
    val links: TrxLinks? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxLinks(
    val next: String? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxBlock(
    @param:JsonProperty("block_header") val blockHeader: TrxBlockHeader? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxBlockHeader(
    @param:JsonProperty("raw_data") val rawData: TrxRawData? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxRawData(
    val number: Long? = null,
)

/**
 * Detects USDT/USDC deposits on Tron via TronGrid's REST event API. Harder than
 * the ETH monitor: TronGrid serves events by time not block (we query a
 * timestamp window and client-filter by block), returns addresses in several
 * formats (hex with/without the 0x41 prefix, or Base58), and paginates.
 *
 * Runs single-instance under the scheduler's @SchedulerLock; [tick] catches its
 * own errors.
 */
@Component
class CryptoTrxDepositMonitor(
    private val trxRestClient: RestClient,
    private val cryptoProperties: CryptoProperties,
    private val cryptoAddressRepository: CryptoAddressRepository,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val cryptoSyncStateRepository: CryptoSyncStateRepository,
    private val cryptoPriceService: CryptoPriceService,
    private val cryptoBalanceService: CryptoBalanceService,
    private val cryptoDepositIntentService: CryptoDepositIntentService,
) : CryptoDepositMonitor {
    private val log = LoggerFactory.getLogger(javaClass)

    override val network = CryptoNetwork.TRX

    override fun tick() {
        val config = cryptoProperties.networks.trx

        if (!config.enabled) return

        try {
            val currentBlock = fetchCurrentBlock()
            val syncState = loadOrInit(currentBlock)

            val addressByHex41 =
                cryptoAddressRepository
                    .findAllByNetwork(network)
                    .associateBy { normalizeTronAddress(it.address) }

            if (addressByHex41.isNotEmpty()) {
                scanEvents(config, syncState.lastProcessedBlock, addressByHex41)
            }

            advanceConfirmations(config, currentBlock)

            cryptoSyncStateRepository.save(
                syncState.copy(
                    lastProcessedBlock = maxOf(syncState.lastProcessedBlock, currentBlock),
                    latestKnownBlock = currentBlock,
                ),
            )
        } catch (e: Exception) {
            log.warn("TRX deposit monitor tick failed: {}", e.message)
        }
    }

    private fun scanEvents(
        config: CryptoProperties.Network,
        lastProcessedBlock: Long,
        addressByHex41: Map<String, CryptoAddress>,
    ) {
        val since = System.currentTimeMillis() - (config.pollIntervalSeconds * 1000 + TIMESTAMP_BUFFER_MS)

        tokensOf(config).forEach { (token, spec) ->
            if (spec.contractAddress.isBlank()) return@forEach

            var uri: String? =
                "/v1/contracts/${spec.contractAddress}/events" +
                    "?event_name=Transfer&only_confirmed=true&min_block_timestamp=$since&limit=$PAGE_SIZE"
            var pages = 0

            while (uri != null && pages < MAX_PAGES_PER_TOKEN) {
                val response =
                    trxRestClient
                        .get()
                        .uri(uri)
                        .retrieve()
                        .body(TrxEventsResponse::class.java)

                response
                    ?.data
                    .orEmpty()
                    .filter { (it.blockNumber ?: 0) > lastProcessedBlock }
                    .mapNotNull { toDeposit(it, token, spec.decimals, addressByHex41) }
                    .forEach { saveDetected(it) }

                uri = response?.meta?.links?.next
                pages++
            }
        }
    }

    /**
     * Parses one TronGrid Transfer event to a DETECTED deposit, or null if it is
     * not to one of our addresses. Pure — driven by fixtures in the unit tests.
     */
    internal fun toDeposit(
        event: TrxEvent,
        token: CryptoToken,
        decimals: Int,
        addressByHex41: Map<String, CryptoAddress>,
    ): CryptoDeposit? {
        val result = event.result ?: return null
        val toRaw = result["to"] ?: return null
        val cryptoAddress = addressByHex41[normalizeTronAddress(toRaw)] ?: return null
        val value = result["value"]?.let { BigInteger(it) } ?: return null

        val amount = BigDecimal(value).movePointLeft(decimals)

        return CryptoDeposit(
            user = cryptoAddress.user,
            address = cryptoAddress,
            network = network,
            token = token,
            txHash = event.transactionId ?: return null,
            logIndex = event.eventIndex ?: 0,
            fromAddress = result["from"]?.let { normalizeTronAddress(it) },
            amount = amount,
            amountUsd = cryptoPriceService.toUsd(token, amount).setScale(4, RoundingMode.DOWN),
            blockNumber = event.blockNumber,
        )
    }

    /**
     * Normalises the several address shapes TronGrid emits — Base58 ("T…"), hex
     * with a leading "0x", or bare 40/42-char hex — to a lowercased 42-char
     * "41…" hex string, matching how our own addresses are keyed.
     *
     * Delegates to [CryptoAddressNormalizer], which is shared with the
     * account-link graph so both sides key addresses identically. The fallback
     * preserves this monitor's original contract of always returning a string:
     * an unparseable value used to become a lookup key that simply matched
     * nothing, and it must keep doing that rather than start throwing.
     */
    internal fun normalizeTronAddress(address: String): String = CryptoAddressNormalizer.normalize(network, address) ?: address.lowercase()

    private fun saveDetected(deposit: CryptoDeposit) {
        if (cryptoDepositRepository.findByNetworkAndTxHashAndLogIndex(network, deposit.txHash, deposit.logIndex) != null) {
            return
        }

        // Matched to an open request here, at detection, rather than at
        // crediting: the wizard's whole job is to show the transfer arriving
        // and its confirmations climbing, which is the window before it is
        // credited. Best-effort by design — an unmatched transfer is credited
        // exactly the same.
        cryptoDepositRepository.save(cryptoDepositIntentService.attach(deposit))
    }

    private fun advanceConfirmations(
        config: CryptoProperties.Network,
        currentBlock: Long,
    ) {
        cryptoDepositRepository
            .findAllByNetworkAndStatusIn(network, listOf(CryptoDepositStatus.DETECTED, CryptoDepositStatus.CONFIRMED))
            .forEach { deposit ->
                try {
                    processConfirmation(config, currentBlock, deposit)
                } catch (e: Exception) {
                    log.warn("Failed to advance TRX deposit {}: {}", deposit.id, e.message)
                }
            }
    }

    private fun processConfirmation(
        config: CryptoProperties.Network,
        currentBlock: Long,
        deposit: CryptoDeposit,
    ) {
        val blockNumber = deposit.blockNumber ?: return
        val confirmations = (currentBlock - blockNumber + 1).coerceAtLeast(0).toInt()
        val confirmed = confirmations >= config.confirmationsRequired

        val newStatus =
            if (deposit.status == CryptoDepositStatus.DETECTED && confirmed) {
                CryptoDepositStatus.CONFIRMED
            } else {
                deposit.status
            }

        val saved = cryptoDepositRepository.save(deposit.copy(status = newStatus, confirmations = confirmations))

        if (saved.status == CryptoDepositStatus.CONFIRMED) {
            cryptoBalanceService.creditDeposit(saved)
        }
    }

    private fun fetchCurrentBlock(): Long {
        val block =
            trxRestClient
                .post()
                .uri("/wallet/getnowblock")
                .retrieve()
                .body(TrxBlock::class.java)

        return block?.blockHeader?.rawData?.number
            ?: throw IllegalStateException("TronGrid returned no current block")
    }

    private fun loadOrInit(currentBlock: Long): CryptoSyncState =
        cryptoSyncStateRepository.findByNetwork(network)
            ?: cryptoSyncStateRepository.save(
                CryptoSyncState(network = network, lastProcessedBlock = currentBlock, latestKnownBlock = currentBlock),
            )

    private fun tokensOf(config: CryptoProperties.Network) =
        listOf(
            CryptoToken.USDT to config.tokens.usdt,
            CryptoToken.USDC to config.tokens.usdc,
        )

    companion object {
        /** TronGrid filters events by time, not block; widen the window past one poll to avoid gaps. */
        private const val TIMESTAMP_BUFFER_MS = 30_000L
        private const val PAGE_SIZE = 200
        private const val MAX_PAGES_PER_TOKEN = 10

        /** A raw Tron address is 20 bytes = 40 hex chars before the 0x41 prefix. */
    }
}
