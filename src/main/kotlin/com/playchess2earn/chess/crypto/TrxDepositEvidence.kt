package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import java.math.BigInteger

/** `/walletsolidity/gettransactioninfobyid`: what a TRON node holds about a solidified transaction; `{}` when it holds nothing. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxTransactionInfo(
    val id: String? = null,
    val blockNumber: Long? = null,
    val receipt: TrxReceipt? = null,
    val log: List<TrxLog>? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxReceipt(
    val result: String? = null,
)

/** One event of the transaction: `address` is the contract's 20-byte hex, without TRON's 41 prefix. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class TrxLog(
    val address: String = "",
    val topics: List<String> = emptyList(),
    val data: String = "",
)

/**
 * Judges a TRC-20 deposit against what a second TRON node's solidity API holds
 * for its transaction (EG-860). The solidity API answers only for blocks that
 * can no longer be reverted, so a transaction it knows is as deep as it gets.
 * The deposit's log index is TronGrid's event index, the position in `log`.
 */
object TrxDepositEvidence {
    private const val TRANSFER_TOPIC = "ddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef"
    private const val ADDRESS_HEX_LEN = 40

    fun judge(
        info: TrxTransactionInfo?,
        deposit: CryptoDeposit,
        contract: String,
        decimals: Int,
    ): CryptoDepositVerdict {
        if (info?.id == null) return CryptoDepositVerdict.UNAVAILABLE
        if (info.receipt?.result != "SUCCESS") return CryptoDepositVerdict.MISMATCH

        val log = info.log.orEmpty().getOrNull(deposit.logIndex) ?: return CryptoDepositVerdict.MISMATCH
        val same =
            sameAddress("41" + log.address, contract) &&
                log.topics.size >= 3 &&
                log.topics[0].equals(TRANSFER_TOPIC, ignoreCase = true) &&
                sameAddress("41" + log.topics[2].takeLast(ADDRESS_HEX_LEN), deposit.address.address) &&
                runCatching { BigInteger(log.data, 16) }.getOrNull() == EthDepositEvidence.rawAmount(deposit, decimals) &&
                info.blockNumber == deposit.blockNumber

        return if (same) CryptoDepositVerdict.MATCHES else CryptoDepositVerdict.MISMATCH
    }

    /** Two unparseable addresses are not the same address. */
    private fun sameAddress(
        a: String,
        b: String,
    ): Boolean {
        val left = CryptoAddressNormalizer.normalize(CryptoNetwork.TRX, a) ?: return false

        return left == CryptoAddressNormalizer.normalize(CryptoNetwork.TRX, b)
    }
}
