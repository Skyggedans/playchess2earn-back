package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.util.CryptoErc20
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigInteger

class CryptoErc20Test {
    private val to = "0x70997970C51812dc3A010C7d01b50e0d17dc79C8"

    @Test
    fun `transfer encodes the standard selector and pads the arguments`() {
        val data = CryptoErc20.transferData(to, BigInteger.valueOf(1_000_000))

        // selector a9059cbb + 32-byte address word + 32-byte amount word
        assertThat(data).startsWith("0xa9059cbb")
        assertThat(data).hasSize("0x".length + 8 + 64 + 64)
        assertThat(data.lowercase()).endsWith(BigInteger.valueOf(1_000_000).toString(16).padStart(64, '0'))
    }

    @Test
    fun `balanceOf encodes its selector`() {
        assertThat(CryptoErc20.balanceOfData(to)).startsWith("0x70a08231")
    }

    @Test
    fun `decodeBalance reads the uint256 return word`() {
        val encoded = "0x" + BigInteger.valueOf(123_456).toString(16).padStart(64, '0')

        assertThat(CryptoErc20.decodeBalance(encoded)).isEqualTo(BigInteger.valueOf(123_456))
    }
}
