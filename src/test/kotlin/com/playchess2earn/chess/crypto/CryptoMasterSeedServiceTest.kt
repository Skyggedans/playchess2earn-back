package com.playchess2earn.chess.crypto

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test


class CryptoMasterSeedServiceTest {

    private fun service(mnemonic: String) =
        CryptoMasterSeedService(CryptoProperties(masterMnemonic = mnemonic))

    @Test
    fun `derivation is deterministic and network-specific`() {
        val service = service(TEST_MNEMONIC)

        val eth = service.deriveKey(CryptoNetwork.ETH, 7)
        val trx = service.deriveKey(CryptoNetwork.TRX, 7)

        assertThat(service.deriveKey(CryptoNetwork.ETH, 7).privateKey).isEqualTo(eth.privateKey)
        assertThat(trx.privateKey).isNotEqualTo(eth.privateKey)
    }

    @Test
    fun `derivation path encodes the coin type and index`() {
        val service = service(TEST_MNEMONIC)

        assertThat(service.derivationPath(CryptoNetwork.ETH, 42)).isEqualTo("m/44'/60'/0'/0/42")
        assertThat(service.derivationPath(CryptoNetwork.TRX, 42)).isEqualTo("m/44'/195'/0'/0/42")
    }

    @Test
    fun `index outside the non-hardened range is rejected`() {
        val service = service(TEST_MNEMONIC)

        assertThatThrownBy { service.deriveKey(CryptoNetwork.ETH, 1L shl 31) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `an invalid mnemonic fails when the key is built`() {
        val service = service("clearly not a valid bip39 mnemonic phrase at all")

        assertThatThrownBy { service.deriveKey(CryptoNetwork.ETH, 0) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `an enabled network with a blank mnemonic fails fast at construction`() {
        val properties = CryptoProperties(
            masterMnemonic = "",
            networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
        )

        assertThatThrownBy { CryptoMasterSeedService(properties) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    companion object {
        const val TEST_MNEMONIC = "test test test test test test test test test test test junk"
    }
}
