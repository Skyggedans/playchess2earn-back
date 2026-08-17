package com.playchess2earn.chess.crypto

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * One comparable key per address, per network.
 *
 * This is load-bearing for account linking: a TRX deposit stores the lowercased
 * `41…` hex TronGrid emits while a TRX withdrawal stores the Base58 `T…` the
 * user pasted. Those are different alphabets for the same address, so without
 * this they simply never match and the strongest link signal produces nothing.
 */
class CryptoAddressNormalizerTest {
    private fun eth(address: String?) = CryptoAddressNormalizer.normalize(CryptoNetwork.ETH, address)

    private fun trx(address: String?) = CryptoAddressNormalizer.normalize(CryptoNetwork.TRX, address)

    @Test
    fun `a checksummed ethereum address and its lowercase form are one key`() {
        // Log topics arrive lowercase; a user-typed destination is routinely
        // EIP-55 checksummed. Same address, and they must collide.
        val checksummed = "0x52908400098527886E0F7030069857D2E4169EE7"

        assertThat(eth(checksummed)).isEqualTo(eth(checksummed.lowercase()))
        assertThat(eth(checksummed)).isEqualTo("0x52908400098527886e0f7030069857d2e4169ee7")
    }

    @Test
    fun `surrounding whitespace does not make a different account`() {
        assertThat(eth("  0x52908400098527886e0f7030069857d2e4169ee7  "))
            .isEqualTo(eth("0x52908400098527886e0f7030069857d2e4169ee7"))
    }

    @Test
    fun `a tron address in hex, prefixed hex and bare hex are one key`() {
        val bare = "a614f803b6fd780986a42c78ec9c7f77e6ded13c"

        assertThat(trx("41$bare")).isEqualTo("41$bare")
        assertThat(trx("0x41$bare")).isEqualTo("41$bare")
        assertThat(trx(bare)).isEqualTo("41$bare")
        assertThat(trx("41${bare.uppercase()}")).isEqualTo("41$bare")
    }

    @Test
    fun `an unparseable value is refused rather than given a placeholder`() {
        // A fallback string would become a join key on which unrelated garbage
        // matches other unrelated garbage — and this links people's accounts.
        assertThat(eth("not-an-address")).isNull()
        assertThat(eth("0xdeadbeef")).isNull()
        assertThat(trx("!!!")).isNull()
        assertThat(eth(null)).isNull()
        assertThat(eth("")).isNull()
        assertThat(eth("   ")).isNull()
    }

    @Test
    fun `two different unparseable values do not collide`() {
        // Both null, so neither can be grouped with the other.
        assertThat(eth("garbage-one")).isNull()
        assertThat(eth("garbage-two")).isNull()
    }

    @Test
    fun `an ethereum address is not accepted as a tron one`() {
        // Wrong length once the 41 prefix logic runs, and vice versa — the two
        // networks must never share a key.
        val ethAddress = "0x52908400098527886e0f7030069857d2e4169ee7"

        assertThat(trx(ethAddress)).isNotEqualTo(eth(ethAddress))
    }

    @Test
    fun `a tron address missing its checksum is refused`() {
        assertThat(trx("TTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTTT")).isNull()
    }
}
