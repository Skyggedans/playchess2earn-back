package com.playchess2earn.chess.crypto

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The settings a network mode must agree with (EG-851).
 *
 * The test site and the real site never share a database, and this check is
 * what keeps an `.env` edit from quietly making one into the other: a mainnet
 * boot with test credits or a testnet chain id, or a testnet boot pointed at a
 * mainnet chain, is refused before a single block is read.
 */
class CryptoNetworkModeCheckTest {
    @Test
    fun `crypto on with no mode names CRYPTO_NETWORK_MODE`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(mode = null, eth = sepolia), testCreditsEnabled = false)

        assertThat(violations).anyMatch { it.contains("CRYPTO_NETWORK_MODE") }
    }

    @Test
    fun `mainnet on the Sepolia chain id names ETH_CHAIN_ID`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(MAINNET, eth = sepolia), testCreditsEnabled = false)

        assertThat(violations).anyMatch { it.contains("ETH_CHAIN_ID") }
    }

    @Test
    fun `mainnet on Nile names TRX_API_URL`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(MAINNET, trx = nile), testCreditsEnabled = false)

        assertThat(violations).anyMatch { it.contains("TRX_API_URL") }
    }

    @Test
    fun `mainnet with test credits names MONEY_TEST_CREDITS_ENABLED`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(MAINNET, eth = ethMainnet), testCreditsEnabled = true)

        assertThat(violations).anyMatch { it.contains("MONEY_TEST_CREDITS_ENABLED") }
    }

    @Test
    fun `testnet on chain id 1 names ETH_CHAIN_ID`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(TESTNET, eth = ethMainnet), testCreditsEnabled = false)

        assertThat(violations).anyMatch { it.contains("ETH_CHAIN_ID") }
    }

    @Test
    fun `testnet on the mainnet TronGrid names TRX_API_URL`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(TESTNET, trx = trxMainnet), testCreditsEnabled = false)

        assertThat(violations).anyMatch { it.contains("TRX_API_URL") }
    }

    @Test
    fun `both networks off asks for no mode`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(mode = null), testCreditsEnabled = true)

        assertThat(violations).isEmpty()
    }

    @Test
    fun `a disabled network's settings are not judged`() {
        val crypto = crypto(MAINNET, eth = ethMainnet, trx = nile.copy(enabled = false))

        assertThat(CryptoNetworkModeCheck.violations(crypto, testCreditsEnabled = false)).isEmpty()
    }

    @Test
    fun `testnet on Sepolia and Nile with test credits is consistent`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(TESTNET, sepolia, nile), testCreditsEnabled = true)

        assertThat(violations).isEmpty()
    }

    @Test
    fun `mainnet on chain 1 and api trongrid io without credits is consistent`() {
        val crypto = crypto(MAINNET, ethMainnet, trxMainnet)

        assertThat(CryptoNetworkModeCheck.violations(crypto, testCreditsEnabled = false)).isEmpty()
    }

    @Test
    fun `anyNetworkEnabled sees either chain`() {
        assertThat(crypto(mode = null).anyNetworkEnabled()).isFalse()
        assertThat(crypto(mode = null, eth = sepolia).anyNetworkEnabled()).isTrue()
        assertThat(crypto(mode = null, trx = nile).anyNetworkEnabled()).isTrue()
    }

    /** One node's word is not enough for real money (EG-860). */
    @Test
    fun `mainnet without a second ETH source names ETH_VERIFY_RPC_URL`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(MAINNET, eth = ethMainnet.copy(verifyUrl = "")), testCreditsEnabled = false)

        assertThat(violations).anyMatch { it.contains("ETH_VERIFY_RPC_URL") }
    }

    @Test
    fun `mainnet without a second TRON source names TRX_VERIFY_API_URL`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(MAINNET, trx = trxMainnet.copy(verifyUrl = " ")), testCreditsEnabled = false)

        assertThat(violations).anyMatch { it.contains("TRX_VERIFY_API_URL") }
    }

    @Test
    fun `a second source on the first one's host is no second source`() {
        val eth = ethMainnet.copy(verifyUrl = "https://ethereum-rpc.publicnode.com/")
        val trx = trxMainnet.copy(verifyUrl = "https://api.trongrid.io")
        val violations = CryptoNetworkModeCheck.violations(crypto(MAINNET, eth, trx), testCreditsEnabled = false)

        assertThat(violations).anyMatch { it.contains("ETH_VERIFY_RPC_URL") }
        assertThat(violations).anyMatch { it.contains("TRX_VERIFY_API_URL") }
    }

    @Test
    fun `testnet asks for no second source`() {
        val violations = CryptoNetworkModeCheck.violations(crypto(TESTNET, sepolia, nile), testCreditsEnabled = false)

        assertThat(violations).isEmpty()
    }

    private companion object {
        val TESTNET = CryptoNetworkMode.TESTNET
        val MAINNET = CryptoNetworkMode.MAINNET

        val sepolia = CryptoProperties.Network(enabled = true, chainId = 11_155_111)
        val ethMainnet = CryptoProperties.Network(enabled = true, chainId = 1, rpcUrl = "https://ethereum-rpc.publicnode.com", verifyUrl = "https://eth.drpc.org")
        val nile = CryptoProperties.Network(enabled = true, apiUrl = "https://nile.trongrid.io")
        val trxMainnet = CryptoProperties.Network(enabled = true, apiUrl = "https://api.trongrid.io", verifyUrl = "https://tron-rpc.publicnode.com")

        fun crypto(
            mode: CryptoNetworkMode?,
            eth: CryptoProperties.Network = CryptoProperties.Network(),
            trx: CryptoProperties.Network = CryptoProperties.Network(),
        ) = CryptoProperties(networkMode = mode, networks = CryptoProperties.Networks(eth = eth, trx = trx))
    }
}
