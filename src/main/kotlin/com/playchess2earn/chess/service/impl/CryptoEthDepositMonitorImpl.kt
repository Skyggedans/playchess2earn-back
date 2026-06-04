package com.playchess2earn.chess.service.impl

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
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.web3j.abi.EventEncoder
import org.web3j.abi.TypeReference
import org.web3j.abi.datatypes.Address
import org.web3j.abi.datatypes.Event
import org.web3j.abi.datatypes.generated.Uint256
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameter
import org.web3j.protocol.core.methods.request.EthFilter
import org.web3j.protocol.core.methods.response.EthLog
import org.web3j.protocol.core.methods.response.Log
import org.web3j.utils.Numeric
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Date

/**
 * Монитор депозитов Ethereum.
 *
 * Опрашивает RPC-ноду через web3j: `eth_blockNumber` + `eth_getLogs` с фильтром по
 * Transfer-событиям токеновых контрактов (USDT, USDC). События со значением `to`,
 * совпадающим с одним из наших адресов, превращаются в [CryptoDeposit] (DETECTED).
 *
 * Алгоритм цикла:
 *   1. Узнаём текущий номер блока.
 *   2. Из [CryptoSyncState] берём последний обработанный блок.
 *   3. Для каждого включённого токена делаем `eth_getLogs` на диапазон (last+1, current].
 *   4. Каждое подходящее событие → INSERT в crypto_deposits (idempotent через unique constraint).
 *   5. Обновляем lastProcessedBlock.
 *   6. Для существующих DETECTED депозитов: confirmations = current - block_number,
 *      при достижении порога — статус CONFIRMED.
 *   7. Для CONFIRMED — вызов [CryptoBalanceService.creditDeposit] (зачисляет USD на баланс,
 *      статус → CREDITED).
 *
 * Диапазон сканирования ограничен [MAX_BLOCK_RANGE] чтобы не упереться в лимиты провайдера
 * (Alchemy free tier — 500 блоков на запрос). Если отстаём — догонимся за несколько тиков.
 */
@Service
class CryptoEthDepositMonitorImpl(
    private val web3j: Web3j,
    private val cryptoProperties: CryptoProperties,
    private val cryptoAddressRepository: CryptoAddressRepository,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val cryptoSyncStateRepository: CryptoSyncStateRepository,
    private val cryptoBalanceService: CryptoBalanceService,
    private val cryptoPriceService: CryptoPriceService,
) : CryptoDepositMonitor {

    private val log = LoggerFactory.getLogger(javaClass)

    override val network: CryptoNetwork = CryptoNetwork.ETH

    override fun tick() {
        if (!cryptoProperties.networks.eth.enabled) return

        val currentBlock = try {
            web3j.ethBlockNumber().send().blockNumber.toLong()
        } catch (e: Exception) {
            log.warn("ETH: failed to fetch latest block, skipping tick: {}", e.message)
            return
        }

        try {
            scanNewBlocks(currentBlock)
        } catch (e: Exception) {
            log.error("ETH: error scanning new blocks", e)
        }

        try {
            processPending(currentBlock)
        } catch (e: Exception) {
            log.error("ETH: error processing pending deposits", e)
        }
    }

    /**
     * Сканирует блоки от lastProcessedBlock+1 до currentBlock на наличие Transfer-событий
     * на наши адреса. Каждое попадание превращается в DETECTED-депозит.
     */
    private fun scanNewBlocks(currentBlock: Long) {
        val syncState = getOrCreateSyncState(currentBlock)
        val fromBlock = syncState.lastProcessedBlock + 1
        if (fromBlock > currentBlock) return // нет новых блоков

        val toBlock = minOf(fromBlock + MAX_BLOCK_RANGE - 1, currentBlock)

        val ourAddresses = cryptoAddressRepository
            .findAllByNetwork(CryptoNetwork.ETH)
            .associateBy { it.address.lowercase() }

        if (ourAddresses.isNotEmpty()) {
            for ((tokenKey, tokenConfig) in cryptoProperties.networks.eth.tokens) {
                val token = parseToken(tokenKey) ?: continue
                scanTokenTransfers(token, tokenConfig, fromBlock, toBlock, ourAddresses)
            }
        }

        syncState.lastProcessedBlock = toBlock
        syncState.lastSyncedAt = Date()
        cryptoSyncStateRepository.save(syncState)
    }

    /** Запрос eth_getLogs на один токеновый контракт и обработка результатов. */
    private fun scanTokenTransfers(
        token: CryptoToken,
        tokenConfig: CryptoProperties.TokenConfig,
        fromBlock: Long,
        toBlock: Long,
        ourAddresses: Map<String, CryptoAddress>,
    ) {
        val filter = EthFilter(
            DefaultBlockParameter.valueOf(BigInteger.valueOf(fromBlock)),
            DefaultBlockParameter.valueOf(BigInteger.valueOf(toBlock)),
            tokenConfig.contractAddress,
        ).apply {
            addSingleTopic(TRANSFER_EVENT_SIGNATURE)
        }

        val response = web3j.ethGetLogs(filter).send()
        if (response.hasError()) {
            log.warn("ETH: eth_getLogs error for {}: {}", token, response.error.message)
            return
        }

        for (logResult in response.logs) {
            val logObj = logResult.get() as? Log ?: continue
            handleTransferLog(logObj, token, tokenConfig, ourAddresses)
        }
    }

    /** Парсит один Transfer-лог и при попадании в наши адреса создаёт CryptoDeposit. */
    private fun handleTransferLog(
        logObj: Log,
        token: CryptoToken,
        tokenConfig: CryptoProperties.TokenConfig,
        ourAddresses: Map<String, CryptoAddress>,
    ) {
        val topics = logObj.topics ?: return
        if (topics.size < 3) return // Transfer event имеет 3 topic: signature, from, to

        // topic[2] = `to` (32-байтное hex с padding); реальный адрес — последние 40 hex-символов
        val toTopic = topics[2]
        val toAddress = "0x" + toTopic.lowercase().takeLast(40)
        val cryptoAddress = ourAddresses[toAddress] ?: return

        val rawValue = try {
            Numeric.decodeQuantity(logObj.data)
        } catch (e: Exception) {
            log.warn("ETH: failed to decode log value tx={}: {}", logObj.transactionHash, e.message)
            return
        }
        val amount = BigDecimal(rawValue).movePointLeft(tokenConfig.decimals)
        val amountUsd = cryptoPriceService.toUsd(amount, token)

        val logIndex = logObj.logIndex.toInt()
        val existing = cryptoDepositRepository.findByNetworkAndTxHashAndLogIndex(
            CryptoNetwork.ETH, logObj.transactionHash, logIndex,
        )
        if (existing != null) return // idempotency

        val deposit = CryptoDeposit(
            user = cryptoAddress.user,
            cryptoAddress = cryptoAddress,
            network = CryptoNetwork.ETH,
            token = token,
            address = cryptoAddress.address,
            txHash = logObj.transactionHash,
            logIndex = logIndex,
            blockNumber = logObj.blockNumber.toLong(),
            amount = amount,
            amountUsd = amountUsd,
            confirmations = 0,
            status = CryptoDepositStatus.DETECTED,
        )

        try {
            cryptoDepositRepository.save(deposit)
            log.info(
                "ETH deposit DETECTED: user_id={} token={} amount={} tx={}",
                cryptoAddress.user.id, token, amount, logObj.transactionHash,
            )
        } catch (e: DataIntegrityViolationException) {
            // Параллельный поток уже вставил — норма, продолжаем
        }
    }

    /**
     * Обновляет статусы pending депозитов:
     *   - DETECTED → confirmations растут → CONFIRMED при достижении порога;
     *   - CONFIRMED → [CryptoBalanceService.creditDeposit] → CREDITED.
     */
    private fun processPending(currentBlock: Long) {
        val required = cryptoProperties.networks.eth.confirmationsRequired

        // Шаг 1: DETECTED → CONFIRMED
        val detected = cryptoDepositRepository.findAllByNetworkAndStatus(
            CryptoNetwork.ETH, CryptoDepositStatus.DETECTED,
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

        // Шаг 2: CONFIRMED → CREDITED (через сервис баланса, атомарно)
        val confirmed = cryptoDepositRepository.findAllByNetworkAndStatus(
            CryptoNetwork.ETH, CryptoDepositStatus.CONFIRMED,
        )
        for (deposit in confirmed) {
            try {
                cryptoBalanceService.creditDeposit(deposit)
            } catch (e: Exception) {
                log.error("ETH: failed to credit deposit id={}", deposit.id, e)
            }
        }
    }

    private fun getOrCreateSyncState(currentBlock: Long): CryptoSyncState {
        cryptoSyncStateRepository.findByNetwork(CryptoNetwork.ETH)?.let { return it }
        // При первом запуске начинаем с текущего блока — не сканируем всю историю
        return cryptoSyncStateRepository.save(
            CryptoSyncState(network = CryptoNetwork.ETH, lastProcessedBlock = currentBlock)
        )
    }

    private fun parseToken(key: String): CryptoToken? =
        runCatching { CryptoToken.valueOf(key.uppercase()) }.getOrNull()

    private companion object {
        /**
         * keccak256("Transfer(address,address,uint256)") — топик сигнатуры события.
         * Считается один раз через web3j EventEncoder, чтобы не хардкодить magic-строку.
         */
        val TRANSFER_EVENT_SIGNATURE: String = EventEncoder.encode(
            Event(
                "Transfer",
                listOf(
                    object : TypeReference<Address>(true) {},
                    object : TypeReference<Address>(true) {},
                    object : TypeReference<Uint256>(false) {},
                )
            )
        )

        /** Ограничение диапазона блоков на один eth_getLogs (free-tier провайдеры режут больше). */
        const val MAX_BLOCK_RANGE: Long = 500
    }
}
