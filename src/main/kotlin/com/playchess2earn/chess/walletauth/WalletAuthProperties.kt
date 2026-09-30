package com.playchess2earn.chess.walletauth

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI
import java.time.Duration

/**
 * Wallet sign-in configuration.
 *
 * [domains] is the important one. It is what the user's wallet DISPLAYS when it
 * asks them to sign, so it is resolved from configuration against the request's
 * `Origin` -- never from the `Host` header. A spoofed Host would otherwise let
 * an attacker mint a challenge that reads as us inside somebody's MetaMask.
 * Mirrors `DeviceAuthProperties.isAllowedRedirectUri`.
 */
@ConfigurationProperties("wallet-auth")
data class WalletAuthProperties(
    val enabled: Boolean = true,
    val domains: List<Domain> = emptyList(),
    val chainId: Long = 1,
    val nonceTtl: Duration = Duration.ofMinutes(5),
    val statement: String =
        "Sign in to PlayChess2Earn. This request will not trigger a blockchain " +
            "transaction or cost any gas.",
    /**
     * The mailbox domain a wallet-created account gets a synthetic address at.
     *
     * Required, not cosmetic: the JWT subject IS the e-mail (`JwtProvider`
     * builds it from `UserPrincipal.getName()` and resolves it back through
     * `findByEmailIgnoringCase`), and `users.email` is unique. An account with no e-mail
     * would 404 on its very first authenticated request.
     *
     * `.invalid` is reserved by RFC 2606, so the address can never be routable
     * and can never collide with a real inbox.
     */
    val syntheticEmailDomain: String = "wallet.playchess2earn.invalid",
    /** Nonce requests allowed per client IP per hour. */
    val nonceRateLimit: Int = 30,
) {
    data class Domain(
        /** What the wallet shows, e.g. `playchess2earn.com` or `localhost:8090`. */
        val domain: String,
        /** The full origin the request must come from. */
        val uri: String,
        val isDefault: Boolean = false,
    )

    /**
     * The domain to mint a challenge for, chosen by the caller's `Origin`.
     *
     * An unrecognised origin falls back to the default rather than echoing what
     * the caller asked for. Returns null only when nothing is configured.
     */
    fun domainFor(origin: String?): Domain? {
        val host = origin?.let { runCatching { URI(it) }.getOrNull() }

        val matched =
            host?.let { parsed ->
                domains.firstOrNull { candidate ->
                    val allowed = runCatching { URI(candidate.uri) }.getOrNull()

                    allowed != null &&
                        allowed.scheme == parsed.scheme &&
                        allowed.host == parsed.host &&
                        allowed.port == parsed.port
                }
            }

        return matched ?: domains.firstOrNull { it.isDefault } ?: domains.firstOrNull()
    }
}
