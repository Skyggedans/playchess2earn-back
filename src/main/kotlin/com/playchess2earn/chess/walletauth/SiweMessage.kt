package com.playchess2earn.chess.walletauth

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * The EIP-4361 ("Sign-In with Ethereum") message, built by us and only ever
 * signed by the client.
 *
 * The client never composes this text. It asks for a challenge, gets the
 * finished string, and passes it to `personal_sign` verbatim; verification then
 * compares against the exact bytes the server minted and stored. That removes a
 * whole class of mismatch bugs, and it closes the hole where an attacker submits
 * a message whose `domain` line reads as somebody else.
 */
object SiweMessage {
    private val iso: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)

    fun build(
        domain: String,
        /** EIP-55 checksummed — the spec requires the mixed-case form here. */
        address: String,
        statement: String,
        uri: String,
        chainId: Long,
        nonce: String,
        issuedAt: Instant,
        expirationTime: Instant,
    ): String =
        buildString {
            appendLine("$domain wants you to sign in with your Ethereum account:")
            appendLine(address)
            appendLine()
            appendLine(statement)
            appendLine()
            appendLine("URI: $uri")
            appendLine("Version: 1")
            appendLine("Chain ID: $chainId")
            appendLine("Nonce: $nonce")
            appendLine("Issued At: ${iso.format(issuedAt)}")
            append("Expiration Time: ${iso.format(expirationTime)}")
        }

    /**
     * The address on line 2.
     *
     * Safe only on a message WE minted and stored. Never call this on anything
     * that arrived in a request body.
     */
    fun addressOf(message: String): String? = message.lineSequence().elementAtOrNull(1)?.trim()

    /** The `Expiration Time` line, or null if the message is not one of ours. */
    fun expirationOf(message: String): Instant? =
        message
            .lineSequence()
            .firstOrNull { it.startsWith(EXPIRATION_PREFIX) }
            ?.removePrefix(EXPIRATION_PREFIX)
            ?.trim()
            ?.let { runCatching { Instant.parse(it) }.getOrNull() }

    private const val EXPIRATION_PREFIX = "Expiration Time: "
}
