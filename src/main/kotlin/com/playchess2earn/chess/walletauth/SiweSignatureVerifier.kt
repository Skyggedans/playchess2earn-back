package com.playchess2earn.chess.walletauth

import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.utils.Numeric
import java.math.BigInteger

/**
 * Recovers the signing address from a `personal_sign` signature.
 *
 * `Sign.signedPrefixedMessageToKey` applies the
 * `\x19Ethereum Signed Message:\n<len>` prefix itself, so it is the exact
 * inverse of what a wallet does — the message must be passed in raw, neither
 * pre-hashed nor pre-prefixed.
 *
 * Every rejection returns null rather than throwing: this runs on an
 * unauthenticated endpoint, where malformed input is the expected case and a
 * thrown exception would answer 500 to what should be a 401.
 */
object SiweSignatureVerifier {
    private const val SIGNATURE_LENGTH = 65

    /** Signatures above n/2 are a second valid encoding of the same proof. */
    private val halfCurveOrder: BigInteger = Sign.CURVE_PARAMS.n.shiftRight(1)

    /** The recovered address, lowercased, or null if the signature is not usable. */
    fun recover(
        message: String,
        signatureHex: String,
    ): String? {
        val bytes = runCatching { Numeric.hexStringToByteArray(signatureHex) }.getOrNull() ?: return null

        if (bytes.size != SIGNATURE_LENGTH) return null

        val r = bytes.copyOfRange(0, 32)
        val s = bytes.copyOfRange(32, 64)

        // MetaMask returns v as 27/28; viem and several mobile wallets return
        // 0/1. web3j REQUIRES 27..34 and throws otherwise, so normalising is not
        // cosmetic -- without it a conforming wallet gets a 500 instead of a
        // session.
        val raw = bytes[64].toInt() and 0xFF
        val v = if (raw < 27) raw + 27 else raw

        if (v != 27 && v != 28) return null

        // web3j does not enforce low-s. The single-use nonce already makes the
        // high-s twin unexploitable; rejecting it keeps signatures canonical so
        // there is one less thing to reason about.
        if (BigInteger(1, s) > halfCurveOrder) return null

        val publicKey =
            runCatching {
                Sign.signedPrefixedMessageToKey(
                    message.toByteArray(Charsets.UTF_8),
                    Sign.SignatureData(v.toByte(), r, s),
                )
            }.getOrNull() ?: return null

        return "0x" + Keys.getAddress(publicKey)
    }
}
