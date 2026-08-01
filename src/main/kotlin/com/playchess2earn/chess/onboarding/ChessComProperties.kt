package com.playchess2earn.chess.onboarding

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Chess.com Published-Data API config. Chess.com has no OAuth, so ownership is
 * proven with a one-time profile-code challenge: we read the public profile and
 * check the player pasted our token into their Name/Location field. The API is
 * read-only and unauthenticated but REQUIRES a descriptive [userAgent] header.
 */
@ConfigurationProperties(prefix = "chesscom")
data class ChessComProperties(
    val enabled: Boolean = false,
    val playerUrl: String = "https://api.chess.com/pub/player",
    val userAgent: String = "PlayChess2Earn/1.0 (+https://playchess2earn.com; contact@playchess2earn.com)",
    val requestTimeoutMs: Int = 10_000,
    /** How long a pending profile-code challenge stays valid. */
    val tokenTtlMinutes: Long = 30,
    /** Minimum gap between successive verify polls, to stay polite to the API. */
    val minPollIntervalSeconds: Long = 10,
)
