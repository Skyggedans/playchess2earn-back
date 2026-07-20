package com.playchess2earn.chess.crypto

import org.springframework.stereotype.Component


/**
 * Supplies the hot-wallet signing keys. A seam so the dev/ENV source can be
 * swapped for a KMS/Vault-backed one in production with no call-site changes —
 * `CryptoEnvSecretProvider` reads the key from config; a `CryptoKmsSecretProvider`
 * (@Profile("prod"), TODO) would fetch it from a secret manager and never log it.
 *
 * The hot-wallet key is a standalone secret, deliberately NOT derived from the
 * master mnemonic: a mnemonic leak must not also drain the hot float.
 */
interface CryptoSecretProvider {
    fun hotWalletPrivateKey(network: CryptoNetwork): String
}

@Component
class CryptoEnvSecretProvider(
    private val cryptoProperties: CryptoProperties,
) : CryptoSecretProvider {
    override fun hotWalletPrivateKey(network: CryptoNetwork): String {
        val key = cryptoProperties.network(network).hotWalletPrivateKey

        require(key.isNotBlank()) { "Hot-wallet private key for $network is not configured" }

        return key
    }
}
