package com.playchess2earn.chess.crypto

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource

/**
 * `crypto.network-mode: ${CRYPTO_NETWORK_MODE:}` reaches the binder as an
 * empty string when the variable is unset (EG-851). It must bind to no mode,
 * not fail the boot of every deployment that runs without crypto.
 */
class CryptoNetworkModeBindingTest {
    @Test
    fun `an unset CRYPTO_NETWORK_MODE binds to no mode`() {
        assertThat(bind("").networkMode).isNull()
    }

    @Test
    fun `TESTNET and a lowercase mainnet both bind`() {
        assertThat(bind("TESTNET").networkMode).isEqualTo(CryptoNetworkMode.TESTNET)
        assertThat(bind("mainnet").networkMode).isEqualTo(CryptoNetworkMode.MAINNET)
    }

    private fun bind(mode: String): CryptoProperties =
        Binder(MapConfigurationPropertySource(mapOf("crypto.network-mode" to mode, "crypto.master-mnemonic" to "")))
            .bindOrCreate("crypto", CryptoProperties::class.java)
}
