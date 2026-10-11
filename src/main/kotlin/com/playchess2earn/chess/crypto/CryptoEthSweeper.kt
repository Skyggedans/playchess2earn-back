package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.util.CryptoErc20
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.web3j.crypto.Credentials
import org.web3j.crypto.RawTransaction
import org.web3j.crypto.TransactionEncoder
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import org.web3j.utils.Numeric
import java.math.BigInteger


/**
 * Ethereum sweep via the gas-station pattern: an ERC-20 transfer must be signed
 * by the deposit address, which holds no ETH, so the hot wallet first tops it up
 * with gas (one tx, recorded in [CryptoDeposit.gasTxHash] so it is sent at most
 * once), then — once that lands — the deposit address transfers its whole token
 * balance to the hot wallet ([CryptoDeposit.sweepTxHash]).
 *
 * Legacy (type-0) transactions for testnet portability; the shared
 * [CryptoNonceManager] owns the hot wallet's nonce (also used by withdrawals).
 */
@Component
class CryptoEthSweeper(
    private val ethWeb3j: Web3j,
    private val cryptoProperties: CryptoProperties,
    private val cryptoMasterSeedService: CryptoMasterSeedService,
    private val cryptoSecretProvider: CryptoSecretProvider,
    private val cryptoNonceManager: CryptoNonceManager,
    private val cryptoDepositRepository: CryptoDepositRepository,
) : CryptoSweeper {

    private val log = LoggerFactory.getLogger(javaClass)

    override val network = CryptoNetwork.ETH

    override fun sweep(deposit: CryptoDeposit) {
        val config = cryptoProperties.networks.eth
        val depositAddress = deposit.address.address
        val tokenContract = config.tokens.spec(deposit.token).contractAddress

        if (tokenContract.isBlank()) return

        val tokenBalance = tokenBalanceOf(tokenContract, depositAddress)

        if (tokenBalance.signum() == 0) {
            // Nothing on-chain to move (already swept, or dust below detection).
            cryptoDepositRepository.save(deposit.copy(status = CryptoDepositStatus.SWEPT))
            return
        }

        val gasPrice = ethWeb3j.ethGasPrice().send().gasPrice
        val gasCost = gasPrice.multiply(BigInteger.valueOf(SWEEP_GAS_LIMIT))
        val nativeBalance = ethWeb3j.ethGetBalance(depositAddress, DefaultBlockParameterName.LATEST).send().balance

        if (nativeBalance < gasCost) {
            fundGas(deposit, depositAddress, gasCost, gasPrice, config)
            return
        }

        if (deposit.sweepTxHash == null) {
            val txHash = sendTokenSweep(deposit, depositAddress, tokenContract, tokenBalance, gasPrice, config)
            cryptoDepositRepository.save(deposit.copy(status = CryptoDepositStatus.SWEEPING, sweepTxHash = txHash))
        }
    }

    override fun pollSweep(deposit: CryptoDeposit) {
        val sweepTxHash = deposit.sweepTxHash ?: return
        val receipt = ethWeb3j.ethGetTransactionReceipt(sweepTxHash).send().transactionReceipt

        if (receipt.isEmpty) return // not mined yet — keep polling, not a failure

        if (receipt.get().isStatusOK) {
            cryptoDepositRepository.save(deposit.copy(status = CryptoDepositStatus.SWEPT))
        } else {
            cryptoDepositRepository.save(
                deposit.copy(status = CryptoDepositStatus.FAILED, failureReason = "Sweep transaction reverted")
            )
        }
    }

    private fun fundGas(
        deposit: CryptoDeposit,
        depositAddress: String,
        gasCost: BigInteger,
        gasPrice: BigInteger,
        config: CryptoProperties.Network,
    ) {
        if (deposit.gasTxHash != null) return // already funded, waiting for it to land

        val hotCredentials = Credentials.create(cryptoSecretProvider.hotWalletPrivateKey(network))
        val value = gasCost.multiply(BigInteger.valueOf(GAS_FUND_MULTIPLIER))

        val txHash =
            cryptoNonceManager.withNextNonce(hotCredentials.address) { nonce ->
                val rawTx =
                    RawTransaction.createEtherTransaction(
                        nonce,
                        gasPrice,
                        BigInteger.valueOf(NATIVE_TRANSFER_GAS),
                        depositAddress,
                        value,
                    )

                broadcast(rawTx, hotCredentials, config.chainId)
            }

        cryptoDepositRepository.save(deposit.copy(status = CryptoDepositStatus.SWEEPING, gasTxHash = txHash))
        log.info("Funded gas for ETH sweep of deposit {} tx {}", deposit.id, txHash)
    }

    private fun sendTokenSweep(
        deposit: CryptoDeposit,
        depositAddress: String,
        tokenContract: String,
        tokenBalance: BigInteger,
        gasPrice: BigInteger,
        config: CryptoProperties.Network,
    ): String {
        val depositCredentials = Credentials.create(
            cryptoMasterSeedService.deriveKey(network, deposit.address.derivationIndex)
        )
        val nonce = ethWeb3j
            .ethGetTransactionCount(depositAddress, DefaultBlockParameterName.PENDING)
            .send()
            .transactionCount
        val data = CryptoErc20.transferData(config.hotWalletAddress, tokenBalance)

        val rawTx = RawTransaction.createTransaction(
            nonce, gasPrice, BigInteger.valueOf(SWEEP_GAS_LIMIT), tokenContract, data
        )

        return broadcast(rawTx, depositCredentials, config.chainId).also {
            log.info("Broadcast ETH token sweep of deposit {} tx {}", deposit.id, it)
        }
    }

    private fun tokenBalanceOf(tokenContract: String, owner: String): BigInteger {
        val call = Transaction.createEthCallTransaction(owner, tokenContract, CryptoErc20.balanceOfData(owner))
        val response = ethWeb3j.ethCall(call, DefaultBlockParameterName.LATEST).send()

        return CryptoErc20.decodeBalance(response.value)
    }

    private fun broadcast(rawTx: RawTransaction, credentials: Credentials, chainId: Long): String {
        val signed = TransactionEncoder.signMessage(rawTx, chainId, credentials)
        val response = ethWeb3j.ethSendRawTransaction(Numeric.toHexString(signed)).send()

        if (response.hasError()) {
            throw IllegalStateException("eth_sendRawTransaction failed: ${response.error.message}")
        }

        return response.transactionHash
    }

    companion object {
        /** Safe upper bound for an ERC-20 transfer (USDT's hidden SSTOREs cost more than USDC's). */
        private const val SWEEP_GAS_LIMIT = 100_000L
        private const val NATIVE_TRANSFER_GAS = 21_000L

        /** Fund extra gas so a price bump between funding and the transfer doesn't strand it. */
        private const val GAS_FUND_MULTIPLIER = 2L
    }
}
