package com.playchess2earn.chess.crypto

import org.web3j.crypto.Hash
import org.web3j.protocol.core.methods.response.TransactionReceipt
import org.web3j.utils.Numeric
import java.math.BigInteger

/**
 * Judges an ERC-20 deposit against the receipt a second Ethereum node returns
 * for its transaction (EG-860). Pure, so every rule is a unit test.
 */
object EthDepositEvidence {
    private val TRANSFER_TOPIC = Hash.sha3String("Transfer(address,address,uint256)")
    private const val ADDRESS_HEX_LEN = 40

    fun judge(
        receipt: TransactionReceipt?,
        head: Long,
        deposit: CryptoDeposit,
        contract: String,
        decimals: Int,
        confirmationsRequired: Int,
    ): CryptoDepositVerdict {
        if (receipt == null) return CryptoDepositVerdict.UNAVAILABLE
        if (receipt.status != "0x1") return CryptoDepositVerdict.MISMATCH

        val log =
            receipt.logs.orEmpty().singleOrNull { it.logIndexRaw != null && it.logIndex.toLong() == deposit.logIndex.toLong() }
                ?: return CryptoDepositVerdict.MISMATCH
        val topics = log.topics.orEmpty()
        val block = log.blockNumberRaw?.let { log.blockNumber.toLong() }
        val same =
            log.address.equals(contract, ignoreCase = true) &&
                topics.size >= 3 &&
                topics[0].equals(TRANSFER_TOPIC, ignoreCase = true) &&
                ("0x" + topics[2].takeLast(ADDRESS_HEX_LEN)).equals(deposit.address.address, ignoreCase = true) &&
                Numeric.toBigInt(log.data) == rawAmount(deposit, decimals) &&
                block != null && block == deposit.blockNumber

        if (!same) return CryptoDepositVerdict.MISMATCH

        return if (head - block!! + 1 >= confirmationsRequired) CryptoDepositVerdict.MATCHES else CryptoDepositVerdict.UNAVAILABLE
    }

    internal fun rawAmount(
        deposit: CryptoDeposit,
        decimals: Int,
    ): BigInteger? = runCatching { deposit.amount.movePointRight(decimals).toBigIntegerExact() }.getOrNull()
}
