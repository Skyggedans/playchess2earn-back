package com.playchess2earn.chess.onboarding

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Lichess OAuth2 (Authorization-Code + PKCE) account-linking config. Lichess is a
 * public client, so there is no client secret — [clientId] is any stable string.
 * A single OAuth round-trip proves ownership AND returns the player's per-speed
 * ratings (`GET /api/account`), so no separate public-API call is needed.
 */
@ConfigurationProperties(prefix = "lichess")
data class LichessProperties(
    val enabled: Boolean = false,
    val clientId: String = "playchess2earn",
    val authorizeUrl: String = "https://lichess.org/oauth",
    val tokenUrl: String = "https://lichess.org/api/token",
    val accountUrl: String = "https://lichess.org/api/account",
    val requestTimeoutMs: Int = 10_000,
    /**
     * Callback origins the client may pass as the OAuth `redirect_uri` (web origins
     * and the mobile custom scheme). The redirect_uri must be byte-identical at
     * authorize and token-exchange time, so the client supplies it and we validate
     * its origin against this allow-list before echoing it into the authorize URL.
     */
    val allowedRedirectUris: List<String> = emptyList(),
    /** How long a started (pending) PKCE authorization stays valid in Redis. */
    val stateTtlMinutes: Long = 10,
)
