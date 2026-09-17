package com.playchess2earn.chess.crypto

import org.springframework.stereotype.Service
import org.web3j.crypto.Bip32ECKeyPair
import org.web3j.crypto.MnemonicUtils


/**
 * The single owner of the master HD key. The mnemonic never leaves this class;
 * callers only ever get derived child keys through [deriveKey], minimising the
 * surface that could log or leak the seed.
 *
 * Key building is lazy so the app still boots with crypto unconfigured (dev, and
 * every test). But if a network IS enabled, the key is built eagerly at
 * construction — a bad or missing mnemonic then fails fast at boot rather than
 * at the first deposit.
 */
@Service
class CryptoMasterSeedService(
    private val cryptoProperties: CryptoProperties,
) {
    private val masterKeyPair: Bip32ECKeyPair by lazy { buildMasterKeyPair() }

    init {
        if (cryptoProperties.networks.eth.enabled || cryptoProperties.networks.trx.enabled) {
            // The read only forces the lazy build (and its validation) at boot.
            val _ = masterKeyPair
        }
    }

    /**
     * Derives the key at `m/44'/{coinType}'/0'/0/{index}`. The first three levels
     * are hardened; the method is pure and thread-safe. [index] must fit the
     * non-hardened BIP-32 range `[0, 2^31)`.
     */
    fun deriveKey(network: CryptoNetwork, index: Long): Bip32ECKeyPair {
        require(index in 0 until (1L shl 31)) { "Derivation index out of range: $index" }

        val path = intArrayOf(
            44 or Bip32ECKeyPair.HARDENED_BIT,
            network.bip44CoinType or Bip32ECKeyPair.HARDENED_BIT,
            0 or Bip32ECKeyPair.HARDENED_BIT,
            0,
            index.toInt(),
        )

        return Bip32ECKeyPair.deriveKeyPair(masterKeyPair, path)
    }

    fun derivationPath(network: CryptoNetwork, index: Long): String =
        "m/44'/${network.bip44CoinType}'/0'/0/$index"

    private fun buildMasterKeyPair(): Bip32ECKeyPair {
        val mnemonic = cryptoProperties.masterMnemonic

        require(mnemonic.isNotBlank()) { "crypto.master-mnemonic must be set when a network is enabled" }
        require(MnemonicUtils.validateMnemonic(mnemonic)) { "crypto.master-mnemonic is not a valid BIP-39 mnemonic" }

        val seed = MnemonicUtils.generateSeed(mnemonic, cryptoProperties.mnemonicPassphrase)

        return Bip32ECKeyPair.generateKeyPair(seed)
    }
}
