package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.util.CryptoBase58
import org.web3j.utils.Numeric

/**
 * Reduces an address to one comparable key per network.
 *
 * Necessary because the same account's address arrives in different shapes
 * depending on which side of the system wrote it: a TRX deposit stores the
 * lowercased `41…` hex TronGrid emits, while a TRX withdrawal stores whatever
 * the user pasted, which is almost always Base58 `T…`. Those are different
 * alphabets for the same address — comparing them as strings finds nothing.
 * ETH is milder but still real: log topics are lowercase while a user-typed
 * destination is routinely EIP-55 checksummed.
 *
 * **This cannot be done in SQL.** Base58 needs a decode, so any query that wants
 * to match addresses has to normalise in Kotlin first.
 *
 * Returns null — never a fallback string — for anything unparseable. A
 * placeholder would become a join key on which unrelated garbage matches other
 * unrelated garbage, and this is used to link people's accounts.
 */
object CryptoAddressNormalizer {
    fun normalize(
        network: CryptoNetwork,
        address: String?,
    ): String? {
        val trimmed = address?.trim()?.takeIf { it.isNotEmpty() } ?: return null

        return when (network) {
            CryptoNetwork.ETH -> normalizeEth(trimmed)
            CryptoNetwork.TRX -> normalizeTron(trimmed)
        }
    }

    private fun normalizeEth(address: String): String? {
        val lower = address.lowercase()

        return if (ETH_PATTERN.matches(lower)) lower else null
    }

    /**
     * Base58 `T…`, `0x41…`, bare `41…` and bare 40-hex all collapse to one
     * lowercased 42-char `41…` key — the shape the deposit monitor stores.
     */
    private fun normalizeTron(address: String): String? {
        val hex =
            try {
                when {
                    address.startsWith("T") -> {
                        Numeric.toHexStringNoPrefix(CryptoBase58.decodeChecked(address))
                    }

                    address.startsWith("0x", ignoreCase = true) -> {
                        withTronPrefix(address.substring(2))
                    }

                    else -> {
                        withTronPrefix(address)
                    }
                }
            } catch (e: Exception) {
                return null
            }

        val lower = hex.lowercase()

        return if (TRON_PATTERN.matches(lower)) lower else null
    }

    private fun withTronPrefix(hex: String): String = if (hex.length == RAW_HEX_LEN) "41$hex" else hex

    private const val RAW_HEX_LEN = 40

    private val ETH_PATTERN = Regex("^0x[0-9a-f]{40}$")
    private val TRON_PATTERN = Regex("^41[0-9a-f]{40}$")
}
