package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * What the client reads to tell the test site from the real one (EG-851).
 *
 * The test site shows a permanent "test money" ribbon on TESTNET; the real
 * site, whose crypto stays off until real money is switched on, answers OFF
 * and shows nothing.
 */
class CryptoNetworkControllerTest {
    @Test
    fun `a testnet deployment answers TESTNET`() {
        assertThat(modeOf(CryptoNetworkMode.TESTNET, enabled = true)).isEqualTo("TESTNET")
    }

    @Test
    fun `a mainnet deployment answers MAINNET`() {
        assertThat(modeOf(CryptoNetworkMode.MAINNET, enabled = true)).isEqualTo("MAINNET")
    }

    @Test
    fun `a deployment with no network on answers OFF whatever mode it names`() {
        assertThat(modeOf(CryptoNetworkMode.TESTNET, enabled = false)).isEqualTo("OFF")
        assertThat(modeOf(null, enabled = false)).isEqualTo("OFF")
    }

    @Test
    fun `the answer goes out as a mode field`() {
        val body = ObjectMapper().registerKotlinModule().writeValueAsString(controller(CryptoNetworkMode.TESTNET, enabled = true).network())

        assertThat(body).isEqualTo("""{"mode":"TESTNET"}""")
    }

    private fun modeOf(
        mode: CryptoNetworkMode?,
        enabled: Boolean,
    ): String = controller(mode, enabled).network().mode

    private fun controller(
        mode: CryptoNetworkMode?,
        enabled: Boolean,
    ) = CryptoNetworkController(
        CryptoProperties(
            networkMode = mode,
            networks = CryptoProperties.Networks(trx = CryptoProperties.Network(enabled = enabled)),
        ),
    )
}
