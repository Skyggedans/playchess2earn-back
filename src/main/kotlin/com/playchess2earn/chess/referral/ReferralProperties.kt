package com.playchess2earn.chess.referral

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal
import java.time.Duration


/**
 * Referral reward economics and code issuance.
 *
 * [publicBaseUrl] is here rather than on the client because the invite link is
 * built server-side: there is no web-origin dart-define, so a mobile client
 * could not construct it. One source of truth.
 *
 * [visitorKeySalt] MUST be set per environment — an empty salt leaves the
 * visitor hash effectively unsalted and trivially reversible from an IP + UA
 * guess.
 */
@ConfigurationProperties(prefix = "referral")
data class ReferralProperties(
    val referrerReward: BigDecimal = BigDecimal("5.00"),

    /**
     * Shown in the invite hero as the friend's welcome boost. Display-only:
     * crediting it needs a wallet, and there isn't one (see `money/MoneyService`).
     */
    val friendBonus: BigDecimal = BigDecimal("3.00"),

    /** How long a reward is held while recent games settle and fair-play runs. */
    val clearingWindow: Duration = Duration.ofDays(14),

    /**
     * How long after signup a code may still be claimed. This window — not any
     * trust in the caller — is what makes the client-driven claim safe: an
     * established account cannot retroactively attribute itself to a referrer.
     */
    val attributionWindow: Duration = Duration.ofDays(7),

    val codeMinLength: Int = 6,
    val leaderboardSize: Int = 5,
    val publicBaseUrl: String = "https://playchess2earn.com",
    val visitorKeySalt: String = "",
)
