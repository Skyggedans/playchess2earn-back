package com.playchess2earn.chess.walletauth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant


class SiweMessageTest {

    private val message = SiweMessage.build(
        domain = "playchess2earn.com",
        address = "0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266",
        statement = "Sign in to PlayChess2Earn.",
        uri = "https://playchess2earn.com",
        chainId = 1,
        nonce = "abc123",
        issuedAt = Instant.parse("2026-08-20T17:00:00Z"),
        expirationTime = Instant.parse("2026-08-20T17:05:00Z"),
    )

    /**
     * Byte-for-byte, because the wallet renders this text to a human deciding
     * whether to sign it, and because the signature is over exactly these bytes.
     */
    @Test
    fun `builds the EIP-4361 layout exactly`() {
        assertThat(message).isEqualTo(
            """
            playchess2earn.com wants you to sign in with your Ethereum account:
            0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266

            Sign in to PlayChess2Earn.

            URI: https://playchess2earn.com
            Version: 1
            Chain ID: 1
            Nonce: abc123
            Issued At: 2026-08-20T17:00:00Z
            Expiration Time: 2026-08-20T17:05:00Z
            """.trimIndent(),
        )
    }

    /**
     * Millisecond precision, matching what every SIWE library emits. Wallets
     * pattern-match on the shape to decide whether to render the friendly
     * sign-in card, and `Instant.now()` on Linux would otherwise print nine
     * fractional digits.
     */
    @Test
    fun `timestamps carry exactly three fractional digits`() {
        val built = SiweMessage.build(
            domain = "playchess2earn.com",
            address = "0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266",
            statement = "Sign in",
            uri = "https://playchess2earn.com",
            chainId = 1,
            nonce = "abc123",
            issuedAt = Instant.parse("2026-08-20T17:00:00Z").plusNanos(123_456_789),
            expirationTime = Instant.parse("2026-08-20T17:05:00Z").plusNanos(987_654_321),
        )

        assertThat(built).contains("Issued At: 2026-08-20T17:00:00.123Z")
        assertThat(built).contains("Expiration Time: 2026-08-20T17:05:00.987Z")
    }

    @Test
    fun `has no trailing newline, so the signed bytes are unambiguous`() {
        assertThat(message).doesNotEndWith("\n")
    }

    @Test
    fun `reads back the address it was built with`() {
        assertThat(SiweMessage.addressOf(message)).isEqualTo("0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266")
    }

    @Test
    fun `reads back the expiry it was built with`() {
        assertThat(SiweMessage.expirationOf(message)).isEqualTo(Instant.parse("2026-08-20T17:05:00Z"))
    }

    /** Never called on caller input -- but it must not throw if it ever is. */
    @Test
    fun `returns null rather than throwing on text that is not one of ours`() {
        assertThat(SiweMessage.expirationOf("hello")).isNull()
        assertThat(SiweMessage.addressOf("hello")).isNull()
        assertThat(SiweMessage.expirationOf("Expiration Time: not-a-date")).isNull()
    }
}
