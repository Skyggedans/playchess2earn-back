package com.playchess2earn.chess.crypto.util

import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Hash
import org.web3j.crypto.Sign
import org.web3j.utils.Numeric
import java.math.BigInteger


/**
 * Tron transaction signing. The one trap that silently produces invalid
 * signatures: a Tron txID is **SHA-256** of the raw_data — NOT keccak256 like
 * Ethereum — and the signature is 65 bytes `r ‖ s ‖ recoveryId` (recid 0/1, i.e.
 * Ethereum's v − 27).
 *
 * Kept pure so a unit test pins the hash function and signature shape; the
 * end-to-end broadcast is only verifiable on a Nile/Shasta testnet run.
 */
object CryptoTrxSigner {
    fun sign(rawDataHex: String, keyPair: ECKeyPair): String {
        val txId = Hash.sha256(Numeric.hexStringToByteArray(rawDataHex))
        val signature = Sign.signMessage(txId, keyPair, false)
        val recoveryId = (signature.v[0].toInt() and 0xFF) - 27

        return Numeric.toHexStringNoPrefix(signature.r) +
            Numeric.toHexStringNoPrefix(signature.s) +
            String.format("%02x", recoveryId)
    }

    /**
     * ABI parameter for `transfer(address,uint256)` (selector excluded): the
     * recipient's 20-byte address and the amount, each left-padded to 32 bytes.
     */
    fun encodeTransferParameter(toHex41: String, amount: BigInteger): String {
        val address20 = toHex41.removePrefix("41").takeLast(RAW_ADDRESS_HEX_LEN)

        return address20.padStart(WORD_HEX_LEN, '0') + amount.toString(16).padStart(WORD_HEX_LEN, '0')
    }

    private const val RAW_ADDRESS_HEX_LEN = 40
    private const val WORD_HEX_LEN = 64
}
