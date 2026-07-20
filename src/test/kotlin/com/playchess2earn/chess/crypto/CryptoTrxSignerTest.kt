package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.util.CryptoTrxSigner
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.web3j.crypto.Hash
import org.web3j.crypto.Sign
import org.web3j.utils.Numeric
import java.math.BigInteger

class CryptoTrxSignerTest {
    private val keyPair =
        CryptoMasterSeedService(CryptoProperties(masterMnemonic = TEST_MNEMONIC))
            .deriveKey(CryptoNetwork.TRX, 0)

    private val rawDataHex = "0a02c1f722080102030405060708"

    @Test
    fun `signature is 65 bytes and deterministic`() {
        val signature = CryptoTrxSigner.sign(rawDataHex, keyPair)

        assertThat(signature).hasSize(130) // 65 bytes r||s||recid
        assertThat(CryptoTrxSigner.sign(rawDataHex, keyPair)).isEqualTo(signature) // RFC-6979 deterministic
        assertThat(CryptoTrxSigner.sign("0aff", keyPair)).isNotEqualTo(signature)
    }

    @Test
    fun `signs the SHA-256 of raw_data, not the keccak256`() {
        val signature = CryptoTrxSigner.sign(rawDataHex, keyPair)

        // Independent reference over SHA-256.
        val sha256 = Sign.signMessage(Hash.sha256(Numeric.hexStringToByteArray(rawDataHex)), keyPair, false)
        val expected =
            Numeric.toHexStringNoPrefix(sha256.r) +
                Numeric.toHexStringNoPrefix(sha256.s) +
                String.format("%02x", (sha256.v[0].toInt() and 0xFF) - 27)
        assertThat(signature).isEqualTo(expected)

        // The keccak256 variant (the classic Tron signing bug) must differ.
        val keccak = Sign.signMessage(Hash.sha3(Numeric.hexStringToByteArray(rawDataHex)), keyPair, false)
        val keccakSig = Numeric.toHexStringNoPrefix(keccak.r) + Numeric.toHexStringNoPrefix(keccak.s)
        assertThat(signature).doesNotStartWith(keccakSig)
    }

    @Test
    fun `transfer parameter is the padded address and amount`() {
        val hex41 = "41" + "a".repeat(40)

        val parameter = CryptoTrxSigner.encodeTransferParameter(hex41, BigInteger.valueOf(255))

        assertThat(parameter).hasSize(128)
        assertThat(parameter).startsWith("0".repeat(24) + "a".repeat(40))
        assertThat(parameter).endsWith("ff".padStart(64, '0'))
    }

    companion object {
        private const val TEST_MNEMONIC = "test test test test test test test test test test test junk"
    }
}
