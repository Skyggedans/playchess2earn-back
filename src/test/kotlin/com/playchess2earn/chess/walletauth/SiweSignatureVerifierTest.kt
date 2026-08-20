package com.playchess2earn.chess.walletauth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.utils.Numeric
import java.math.BigInteger


class SiweSignatureVerifierTest {

    /** Anvil's first default account -- a published key, not a secret. */
    private val keyPair: ECKeyPair = ECKeyPair.create(
        Numeric.toBigInt("0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80"),
    )

    private val address = "0x" + Keys.getAddress(keyPair)

    private fun sign(message: String, vOffset: Int = 0): String {
        val signature = Sign.signPrefixedMessage(message.toByteArray(Charsets.UTF_8), keyPair)

        return Numeric.toHexString(signature.r) +
            Numeric.toHexStringNoPrefix(signature.s) +
            "%02x".format((signature.v[0].toInt() and 0xFF) + vOffset)
    }

    /**
     * A signature produced by a COMPLETELY different implementation (foundry's
     * `cast wallet sign`), pinned verbatim.
     *
     * The round-trip test below signs and recovers with the same library, so it
     * would pass just as happily against a consistently-wrong implementation --
     * a changed prefix, a different hash. Only an external vector catches that,
     * which makes this the single most valuable assertion in the file.
     */
    @Test
    fun `recovers the address from a signature made by an independent implementation`() {
        val message = listOf(
            "localhost:8090 wants you to sign in with your Ethereum account:",
            "0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266",
            "",
            "Sign in to PlayChess2Earn. This request will not trigger a blockchain transaction or cost any gas.",
            "",
            "URI: http://localhost:8090",
            "Version: 1",
            "Chain ID: 1",
            "Nonce: 7f3a9c2e5b1d4a6f8c0e2b4d6a8f0c1e",
            "Issued At: 2026-08-20T17:00:00Z",
            "Expiration Time: 2026-08-20T17:05:00Z",
        ).joinToString("\n")

        val signature =
            "0x98bc483a3066f1b099434b8cf1a5c0c36b4cfda11f293ed3309c90a73f013032" +
                "7e04669f81e25b73c123bc5f903a8f7cc6c1ea9000c7f338984922c735bfa2d81c"

        assertThat(SiweSignatureVerifier.recover(message, signature))
            .isEqualTo("0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266")
    }

    @Test
    fun `recovers the signing address from a personal_sign over the exact message`() {
        val message = "sign me"

        assertThat(SiweSignatureVerifier.recover(message, sign(message)))
            .isEqualToIgnoringCase(address)
    }

    /**
     * MetaMask returns v as 27/28; viem and several mobile wallets return 0/1.
     * web3j throws outside 27..34, so without normalising a conforming wallet
     * would get a 500 instead of a session.
     */
    @Test
    fun `a signature with v as 0 recovers the same address as v as 27`() {
        val message = "sign me"

        assertThat(SiweSignatureVerifier.recover(message, sign(message, vOffset = -27)))
            .isEqualTo(SiweSignatureVerifier.recover(message, sign(message)))
    }

    @Test
    fun `rejects a v outside the recoverable range`() {
        val message = "sign me"

        assertThat(SiweSignatureVerifier.recover(message, sign(message, vOffset = 5))).isNull()
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "0x", "0xdeadbeef", "not-hex-at-all"])
    fun `returns null rather than throwing on a malformed signature`(signature: String) {
        assertThat(SiweSignatureVerifier.recover("sign me", signature)).isNull()
    }

    @Test
    fun `rejects a signature that is not 65 bytes`() {
        val short = sign("sign me").dropLast(2)

        assertThat(SiweSignatureVerifier.recover("sign me", short)).isNull()
        assertThat(SiweSignatureVerifier.recover("sign me", sign("sign me") + "ff")).isNull()
    }

    /** The high-s twin is a second valid encoding of the same proof. */
    @Test
    fun `rejects a non-canonical high-s signature`() {
        val message = "sign me"
        val signature = Sign.signPrefixedMessage(message.toByteArray(Charsets.UTF_8), keyPair)

        val flippedS = Sign.CURVE_PARAMS.n.subtract(BigInteger(1, signature.s))
        val flippedV = if (signature.v[0].toInt() == 27) 28 else 27

        val malleable =
            Numeric.toHexString(signature.r) +
                Numeric.toHexStringNoPrefix(Numeric.toBytesPadded(flippedS, 32)) +
                "%02x".format(flippedV)

        assertThat(SiweSignatureVerifier.recover(message, malleable)).isNull()
    }

    /** Binding, not decorative: the signature must not survive an edited message. */
    @Test
    fun `one changed character in the message recovers a different address`() {
        val signature = sign("sign me")

        assertThat(SiweSignatureVerifier.recover("sign mE", signature))
            .isNotEqualTo(SiweSignatureVerifier.recover("sign me", signature))
    }
}
