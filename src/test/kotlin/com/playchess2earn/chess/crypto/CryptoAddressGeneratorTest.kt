package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.CryptoMasterSeedServiceTest.Companion.TEST_MNEMONIC
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test


class CryptoAddressGeneratorTest {

    private val masterSeedService = CryptoMasterSeedService(CryptoProperties(masterMnemonic = TEST_MNEMONIC))
    private val ethGenerator = CryptoEthAddressGenerator(masterSeedService)
    private val trxGenerator = CryptoTrxAddressGenerator(masterSeedService)

    @Test
    fun `eth addresses match the canonical vectors for the test mnemonic`() {
        // The "test…junk" seed is the standard Anvil/Hardhat dev mnemonic, so
        // these ETH addresses are publicly pinnable known-answer vectors.
        assertThat(ethGenerator.generate(0)).isEqualTo("0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266")
        assertThat(ethGenerator.generate(1)).isEqualTo("0x70997970C51812dc3A010C7d01b50e0d17dc79C8")
        assertThat(ethGenerator.generate(2)).isEqualTo("0x3C44CdDdB6a900fa2b585dd299e03d12FA4293BC")
    }

    @Test
    fun `eth address is 0x-prefixed, 42 chars and deterministic`() {
        val address = ethGenerator.generate(42)

        assertThat(address).startsWith("0x").hasSize(42)
        assertThat(ethGenerator.generate(42)).isEqualTo(address)
    }

    @Test
    fun `trx address is a 34-char T-address and deterministic`() {
        val address = trxGenerator.generate(0)

        assertThat(address).startsWith("T").hasSize(34)
        assertThat(trxGenerator.generate(0)).isEqualTo(address)
        // Frozen golden: self-generated from TEST_MNEMONIC at m/44'/195'/0'/0/0;
        // cross-check against TronWeb/tronscan when first minted.
        assertThat(address).isEqualTo(TRX_GOLDEN_INDEX_0)
    }

    companion object {
        private const val TRX_GOLDEN_INDEX_0 = "TWer2Ygk5TEheHp3TPuYeqxmB6SsGZmaL6"
    }
}
