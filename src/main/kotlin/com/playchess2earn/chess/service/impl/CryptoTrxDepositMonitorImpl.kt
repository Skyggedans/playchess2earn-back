package com.playchess2earn.chess.service.impl

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.entity.CryptoAddress
import com.playchess2earn.chess.entity.CryptoDeposit
import com.playchess2earn.chess.entity.CryptoSyncState
import com.playchess2earn.chess.enums.CryptoDepositStatus
import com.playchess2earn.chess.enums.CryptoNetwork
import com.playchess2earn.chess.enums.CryptoToken
import com.playchess2earn.chess.props.CryptoProperties
import com.playchess2earn.chess.repository.CryptoAddressRepository
import com.playchess2earn.chess.repository.CryptoDepositRepository
import com.playchess2earn.chess.repository.CryptoSyncStateRepository
import com.playchess2earn.chess.service.CryptoBalanceService
import com.playchess2earn.chess.service.CryptoDepositMonitor
import com.playchess2earn.chess.service.CryptoPriceService
import com.playchess2earn.chess.util.CryptoBase58
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Date
import java.util.Locale

/**
 * Монитор депозитов Tron.
 *
 * Использует REST API TronGrid (`https://api.trongrid.io`):
 *   - `POST /wallet/getnowblock` — текущая высота блока.
 *   - `GET /v1/contracts/{contract}/events?event_name=Transfer&...` — поток Transfer-событий
 *     по конкретному токеновому контракту, фильтруется по `min_block_timestamp`.
 *
 * Особенности относительно ETH:
 *   - TronGrid возвращает адреса в hex с префиксом "41" (без 0x). Наши адреса хранятся в Base58
 *     (формат для пользователя). Поэтому в начале цикла строим карту `hex41 → CryptoAddress`
 *     через декодирование Base58Check.
 *   - У TronGrid события фильтруются по таймстампам, не по блокам. Мы запрашиваем "последние
 *     N секунд" (с запасом), затем отсекаем клиентский фильтр по `block_number > lastProcessedBlock`.
 *     Это даёт небольшой over-fetch, который дедуплицируется уникальным индексом БД.
 *   - Пагинация — через `meta.links.next` (полная URL для следующей страницы).
 */
@Service
class CryptoTrxDepositMonitorImpl(
    private val trxRestClient: RestClient,
    private val cryptoProperties: CryptoProperties,
    private val cryptoAddressRepository: CryptoAddressRepository,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val cryptoSyncStateRepository: CryptoSyncStateRepository,
    private val cryptoBalanceService: CryptoBalanceService,
    private val cryptoPriceService: CryptoPriceService,
) : CryptoDepositMonitor {

    private val log = LoggerFactory.getLogger(javaClass)

    override val network: CryptoNetwork = CryptoNetwork.TRX

    override fun tick() {
        if (!cryptoProperties.networks.trx.enabled) return

        val currentBlock = try {
            fetchCurrentBlock()
        } catch (e: Exception) {
            log.warn("TRX: failed to fetch current block: {}", e.message)
            return
        }

        try {
            scanNewEvents(currentBlock)
        } catch (e: Exception) {
            log.error("TRX: error scanning new events", e)
        }

        try {
            processPending(currentBlock)
        } catch (e: Exception) {
            log.error("TRX: error processing pending deposits", e)
        }
    }

    /** Сканирует свежие Transfer-события по всем включённым токенам, создаёт DETECTED депозиты. */
    private fun scanNewEvents(currentBlock: Long) {
        val syncState = getOrCreateSyncState(currentBlock)
        val lastBlock = syncState.lastProcessedBlock
        if (currentBlock <= lastBlock) return

        // Маппинг "наш hex-адрес → сущность" — для быстрого in-memory lookup
        val ourAddressesHex = cryptoAddressRepository
            .findAllByNetwork(CryptoNetwork.TRX)
            .mapNotNull { addr -> base58ToHex41(addr.address)?.let { it.lowercase(Locale.ROOT) to addr } }
            .toMap()

        if (ourAddressesHex.isNotEmpty()) {
            // Берём с запасом по времени: время цикла + запас, переводим в миллисекунды.
            val windowMs = (cryptoProperties.networks.trx.pollIntervalSeconds + EVENT_WINDOW_BUFFER_SECONDS) * 1000
            val sinceMs = System.currentTimeMillis() - windowMs

            for ((tokenKey, tokenConfig) in cryptoProperties.networks.trx.tokens) {
                val token = parseToken(tokenKey) ?: continue
                fetchAndProcessEvents(token, tokenConfig, sinceMs, lastBlock, currentBlock, ourAddressesHex)
            }
        }

        syncState.lastProcessedBlock = currentBlock
        syncState.lastSyncedAt = Date()
        cryptoSyncStateRepository.save(syncState)
    }

    /**
     * Идёт по страницам TronGrid events до тех пор, пока не упрёмся в события старше `lastBlock`
     * или закончатся данные. Каждое подходящее событие → INSERT депозита.
     */
    private fun fetchAndProcessEvents(
        token: CryptoToken,
        tokenConfig: CryptoProperties.TokenConfig,
        sinceMs: Long,
        lastBlock: Long,
        currentBlock: Long,
        ourAddressesHex: Map<String, CryptoAddress>,
    ) {
        var fingerprint: String? = null
        var pagesFetched = 0

        while (pagesFetched < MAX_PAGES_PER_TOKEN) {
            val response = try {
                trxRestClient.get()
                    .uri { builder ->
                        builder.path("/v1/contracts/${tokenConfig.contractAddress}/events")
                            .queryParam("event_name", "Transfer")
                            .queryParam("min_block_timestamp", sinceMs)
                            .queryParam("limit", PAGE_SIZE)
                            .queryParam("order_by", "block_timestamp,asc")
                            .apply { if (fingerprint != null) queryParam("fingerprint", fingerprint) }
                            .build()
                    }
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(TronEventResponse::class.java)
            } catch (e: Exception) {
                log.warn("TRX: events fetch failed for {}: {}", token, e.message)
                return
            }
            pagesFetched++

            if (response == null || !response.success) {
                log.warn("TRX: events response unsuccessful for {}", token)
                return
            }

            for (event in response.data) {
                if (event.blockNumber <= lastBlock || event.blockNumber > currentBlock) continue
                handleTransferEvent(event, token, tokenConfig, ourAddressesHex)
            }

            fingerprint = response.meta?.links?.next?.let { extractFingerprintFromNextLink(it) }
            if (fingerprint == null) break
        }
    }

    private fun handleTransferEvent(
        event: TronEvent,
        token: CryptoToken,
        tokenConfig: CryptoProperties.TokenConfig,
        ourAddressesHex: Map<String, CryptoAddress>,
    ) {
        val toRaw = event.result["to"] ?: event.result["1"] ?: return
        val toHex = normalizeTronHexAddress(toRaw) ?: return
        val cryptoAddress = ourAddressesHex[toHex.lowercase(Locale.ROOT)] ?: return

        val valueStr = event.result["value"] ?: event.result["2"] ?: return
        val rawValue = try {
            BigInteger(valueStr)
        } catch (e: Exception) {
            log.warn("TRX: failed to parse value '{}' tx={}", valueStr, event.transactionId)
            return
        }
        val amount = BigDecimal(rawValue).movePointLeft(tokenConfig.decimals)
        val amountUsd = cryptoPriceService.toUsd(amount, token)

        val existing = cryptoDepositRepository.findByNetworkAndTxHashAndLogIndex(
            CryptoNetwork.TRX, event.transactionId, event.eventIndex,
        )
        if (existing != null) return

        val deposit = CryptoDeposit(
            user = cryptoAddress.user,
            cryptoAddress = cryptoAddress,
            network = CryptoNetwork.TRX,
            token = token,
            address = cryptoAddress.address,
            txHash = event.transactionId,
            logIndex = event.eventIndex,
            blockNumber = event.blockNumber,
            amount = amount,
            amountUsd = amountUsd,
            confirmations = 0,
            status = CryptoDepositStatus.DETECTED,
        )

        try {
            cryptoDepositRepository.save(deposit)
            log.info(
                "TRX deposit DETECTED: user_id={} token={} amount={} tx={}",
                cryptoAddress.user.id, token, amount, event.transactionId,
            )
        } catch (e: DataIntegrityViolationException) {
            // Параллельный insert — норма
        }
    }

    /**
     * Аналог [CryptoEthDepositMonitorImpl.processPending] для Tron: DETECTED → CONFIRMED → CREDITED.
     */
    private fun processPending(currentBlock: Long) {
        val required = cryptoProperties.networks.trx.confirmationsRequired

        val detected = cryptoDepositRepository.findAllByNetworkAndStatus(
            CryptoNetwork.TRX, CryptoDepositStatus.DETECTED,
        )
        for (deposit in detected) {
            val confirmations = (currentBlock - deposit.blockNumber).toInt().coerceAtLeast(0)
            deposit.confirmations = confirmations
            if (confirmations >= required) {
                deposit.status = CryptoDepositStatus.CONFIRMED
                deposit.confirmedAt = Date()
            }
            cryptoDepositRepository.save(deposit)
        }

        val confirmed = cryptoDepositRepository.findAllByNetworkAndStatus(
            CryptoNetwork.TRX, CryptoDepositStatus.CONFIRMED,
        )
        for (deposit in confirmed) {
            try {
                cryptoBalanceService.creditDeposit(deposit)
            } catch (e: Exception) {
                log.error("TRX: failed to credit deposit id={}", deposit.id, e)
            }
        }
    }

    /** `POST /wallet/getnowblock` — текущая высота блокчейна Tron. */
    private fun fetchCurrentBlock(): Long {
        val response = trxRestClient.post()
            .uri("/wallet/getnowblock")
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(TronGetNowBlockResponse::class.java)
        return response?.blockHeader?.rawData?.number
            ?: error("TRX getnowblock returned null block number")
    }

    private fun getOrCreateSyncState(currentBlock: Long): CryptoSyncState {
        cryptoSyncStateRepository.findByNetwork(CryptoNetwork.TRX)?.let { return it }
        return cryptoSyncStateRepository.save(
            CryptoSyncState(network = CryptoNetwork.TRX, lastProcessedBlock = currentBlock)
        )
    }

    /** Перевод Base58-адреса в hex с префиксом "41" (формат, который возвращает TronGrid). */
    private fun base58ToHex41(base58Addr: String): String? = try {
        val payload = CryptoBase58.decodeChecked(base58Addr) // 21 байт: 0x41 + 20-байтный hash
        payload.joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        log.warn("TRX: cannot decode our address '{}': {}", base58Addr, e.message)
        null
    }

    /**
     * Нормализует адрес из TronGrid event-результата к виду "41xxxx..." (42 hex без 0x).
     *
     * TronGrid может вернуть:
     *   - "41abc..." (42 chars) — каноничный hex Tron
     *   - "0x41abc..." — с 0x префиксом
     *   - "abc..." (40 chars) — без префикса "41" (eth-style padding в topic, бывает в payload)
     *   - "T..." Base58 если запрос идёт с visible=true (мы не используем, но защитимся)
     */
    private fun normalizeTronHexAddress(raw: String): String? {
        val trimmed = raw.trim().removePrefix("0x")
        return when {
            trimmed.length == 42 && trimmed.startsWith("41") -> trimmed
            trimmed.length == 40 -> "41$trimmed"
            trimmed.startsWith("T") -> base58ToHex41(trimmed)
            else -> null
        }
    }

    /** URL вида `https://api.trongrid.io/...&fingerprint=XXX` → возвращает XXX. */
    private fun extractFingerprintFromNextLink(nextUrl: String): String? {
        val marker = "fingerprint="
        val idx = nextUrl.indexOf(marker)
        if (idx < 0) return null
        val after = nextUrl.substring(idx + marker.length)
        val end = after.indexOfAny(charArrayOf('&', '#'))
        return if (end < 0) after else after.substring(0, end)
    }

    private fun parseToken(key: String): CryptoToken? =
        runCatching { CryptoToken.valueOf(key.uppercase()) }.getOrNull()

    // ===== TronGrid response models (внутренние, не уходят за пределы пакета) =====

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TronEventResponse(
        val data: List<TronEvent> = emptyList(),
        val success: Boolean = false,
        val meta: TronEventMeta? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TronEvent(
        @JsonProperty("transaction_id") val transactionId: String = "",
        @JsonProperty("block_number") val blockNumber: Long = 0,
        @JsonProperty("block_timestamp") val blockTimestamp: Long = 0,
        @JsonProperty("contract_address") val contractAddress: String? = null,
        @JsonProperty("event_name") val eventName: String? = null,
        val result: Map<String, String> = emptyMap(),
        @JsonProperty("event_index") val eventIndex: Int = 0,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TronEventMeta(
        val fingerprint: String? = null,
        val links: TronEventLinks? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TronEventLinks(
        val next: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TronGetNowBlockResponse(
        @JsonProperty("block_header") val blockHeader: TronBlockHeader? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TronBlockHeader(
        @JsonProperty("raw_data") val rawData: TronBlockRawData,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TronBlockRawData(
        val number: Long = 0,
    )

    private companion object {
        const val PAGE_SIZE: Int = 200
        const val MAX_PAGES_PER_TOKEN: Int = 10                 // защита от бесконечного цикла
        const val EVENT_WINDOW_BUFFER_SECONDS: Long = 30L       // дополнительный буфер на clock skew
    }
}
