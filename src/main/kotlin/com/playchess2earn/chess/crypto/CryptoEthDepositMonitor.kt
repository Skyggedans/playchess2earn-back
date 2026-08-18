package com.playchess2earn.chess.crypto

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.web3j.crypto.Hash
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameter
import org.web3j.protocol.core.methods.request.EthFilter
import org.web3j.protocol.core.methods.response.Log
import org.web3j.utils.Numeric
import java.math.BigDecimal
import java.math.RoundingMode


/**
 * Detects USDT/USDC deposits on Ethereum by scanning ERC-20 `Transfer` logs to
 * our addresses via `eth_getLogs`, in bounded block ranges, and credits them once
 * they have enough confirmations.
 *
 * Runs single-instance under the scheduler's @SchedulerLock, so the detect →
 * confirm → credit steps are never concurrent. [tick] catches its own errors so
 * one bad cycle never stops the scheduler.
 */
@Component
class CryptoEthDepositMonitor(
    private val ethWeb3j: Web3j,
    private val cryptoProperties: CryptoProperties,
    private val cryptoAddressRepository: CryptoAddressRepository,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val cryptoSyncStateRepository: CryptoSyncStateRepository,
    private val cryptoPriceService: CryptoPriceService,
    private val cryptoBalanceService: CryptoBalanceService,
    private val cryptoDepositIntentService: CryptoDepositIntentService,
) : CryptoDepositMonitor {

    private val log = LoggerFactory.getLogger(javaClass)

    override val network = CryptoNetwork.ETH

    override fun tick() {
        val config = cryptoProperties.networks.eth

        if (!config.enabled) return

        try {
            val currentBlock = ethWeb3j.ethBlockNumber().send().blockNumber.toLong()
            val syncState = loadOrInit(currentBlock)

            val from = syncState.lastProcessedBlock + 1
            val to = minOf(currentBlock, from + MAX_BLOCK_RANGE - 1)

            if (from <= to) scanRange(config, from, to)

            advanceConfirmations(config, currentBlock)

            cryptoSyncStateRepository.save(
                syncState.copy(
                    lastProcessedBlock = if (from <= to) to else syncState.lastProcessedBlock,
                    latestKnownBlock = currentBlock,
                )
            )
        } catch (e: Exception) {
            log.warn("ETH deposit monitor tick failed: {}", e.message)
        }
    }

    private fun scanRange(config: CryptoProperties.Network, from: Long, to: Long) {
        val addressByLower = cryptoAddressRepository.findAllByNetwork(network)
            .associateBy { it.address.lowercase() }

        if (addressByLower.isEmpty()) return

        tokensOf(config).forEach { (token, spec) ->
            if (spec.contractAddress.isBlank()) return@forEach

            val filter = EthFilter(
                DefaultBlockParameter.valueOf(from.toBigInteger()),
                DefaultBlockParameter.valueOf(to.toBigInteger()),
                spec.contractAddress,
            ).addSingleTopic(TRANSFER_TOPIC)

            ethWeb3j.ethGetLogs(filter).send().logs
                .mapNotNull { toDeposit(it.get() as Log, token, spec.decimals, addressByLower) }
                .forEach { saveDetected(it) }
        }
    }

    /**
     * Parses one ERC-20 `Transfer` log into a DETECTED deposit, or null if it is
     * not a transfer to one of our addresses. Pure — the unit tests drive it with
     * canned logs.
     */
    internal fun toDeposit(
        logObject: Log,
        token: CryptoToken,
        decimals: Int,
        addressByLower: Map<String, CryptoAddress>,
    ): CryptoDeposit? {
        val topics = logObject.topics ?: return null
        if (topics.size < 3) return null

        val toAddress = "0x" + topics[2].takeLast(ADDRESS_HEX_LEN)
        val cryptoAddress = addressByLower[toAddress.lowercase()] ?: return null

        val amount = BigDecimal(Numeric.toBigInt(logObject.data)).movePointLeft(decimals)

        return CryptoDeposit(
            user = cryptoAddress.user,
            address = cryptoAddress,
            network = network,
            token = token,
            txHash = logObject.transactionHash,
            logIndex = logObject.logIndex.toInt(),
            fromAddress = "0x" + topics[1].takeLast(ADDRESS_HEX_LEN),
            amount = amount,
            amountUsd = cryptoPriceService.toUsd(token, amount).setScale(4, RoundingMode.DOWN),
            blockNumber = logObject.blockNumber?.toLong(),
            blockHash = logObject.blockHash,
        )
    }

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

    private fun advanceConfirmations(config: CryptoProperties.Network, currentBlock: Long) {
        cryptoDepositRepository
            .findAllByNetworkAndStatusIn(network, listOf(CryptoDepositStatus.DETECTED, CryptoDepositStatus.CONFIRMED))
            .forEach { deposit ->
                try {
                    processConfirmation(config, currentBlock, deposit)
                } catch (e: Exception) {
                    log.warn("Failed to advance ETH deposit {}: {}", deposit.id, e.message)
                }
            }
    }

    private fun processConfirmation(config: CryptoProperties.Network, currentBlock: Long, deposit: CryptoDeposit) {
        val blockNumber = deposit.blockNumber ?: return
        val confirmations = (currentBlock - blockNumber + 1).coerceAtLeast(0).toInt()
        val confirmed = confirmations >= config.confirmationsRequired

        val newStatus = if (deposit.status == CryptoDepositStatus.DETECTED && confirmed) {
            CryptoDepositStatus.CONFIRMED
        } else {
            deposit.status
        }

        val saved = cryptoDepositRepository.save(deposit.copy(status = newStatus, confirmations = confirmations))

        if (saved.status == CryptoDepositStatus.CONFIRMED) {
            cryptoBalanceService.creditDeposit(saved)
        }
    }

    private fun loadOrInit(currentBlock: Long): CryptoSyncState =
        cryptoSyncStateRepository.findByNetwork(network)
            ?: cryptoSyncStateRepository.save(
                CryptoSyncState(network = network, lastProcessedBlock = currentBlock, latestKnownBlock = currentBlock)
            )

    private fun tokensOf(config: CryptoProperties.Network) = listOf(
        CryptoToken.USDT to config.tokens.usdt,
        CryptoToken.USDC to config.tokens.usdc,
    )

    companion object {
        /** Alchemy/Infura cap eth_getLogs at ~500–1000 blocks; stay under it and catch up over ticks. */
        private const val MAX_BLOCK_RANGE = 500L

        /** Last 40 hex chars of a 32-byte topic are the 20-byte address. */
        private const val ADDRESS_HEX_LEN = 40

        private val TRANSFER_TOPIC = Hash.sha3String("Transfer(address,address,uint256)")
    }
}
