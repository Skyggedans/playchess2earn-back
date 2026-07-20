package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.util.CryptoBase58
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test


class CryptoBase58Test {

    @Test
    fun `encode then decode round-trips arbitrary bytes`() {
        val samples = listOf(
            byteArrayOf(0, 0, 1, 2, 3),
            "hello world".toByteArray(),
            ByteArray(21) { (it * 7 + 1).toByte() },
        )

        samples.forEach { bytes ->
            assertThat(CryptoBase58.decode(CryptoBase58.encode(bytes))).isEqualTo(bytes)
        }
    }

    @Test
    fun `encodeChecked then decodeChecked round-trips the payload`() {
        val payload = byteArrayOf(0x41) + ByteArray(20) { it.toByte() }

        assertThat(CryptoBase58.decodeChecked(CryptoBase58.encodeChecked(payload))).isEqualTo(payload)
    }

    @Test
    fun `decodeChecked rejects a corrupted checksum`() {
        val good = CryptoBase58.encodeChecked(byteArrayOf(0x41) + ByteArray(20) { it.toByte() })
        val corrupted = good.dropLast(1) + if (good.last() == 'A') 'B' else 'A'

        assertThatThrownBy { CryptoBase58.decodeChecked(corrupted) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `leading zero bytes encode to leading ones`() {
        assertThat(CryptoBase58.encode(byteArrayOf(0, 0, 1))).startsWith("11")
    }

    @Test
    fun `characters outside the alphabet are rejected`() {
        assertThatThrownBy { CryptoBase58.decode("0OIl") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
