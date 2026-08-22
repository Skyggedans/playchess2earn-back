package com.playchess2earn.chess.shared.reputation

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal
import java.time.Duration

/**
 * What each reputation band costs a player in access.
 *
 * These are the perks table on the profile, made real. Until this existed the
 * band was a coloured label: the profile listed "stake capped at $10",
 * "withdrawals held 48 h" and "no tournaments", and nothing anywhere enforced any
 * of it.
 *
 * Configurable, unlike `TribunalCaseType`'s sentences, because these are product
 * dials rather than published verdicts — but the profile copy is generated from
 * the same numbers, so the two cannot drift.
 */
@ConfigurationProperties(prefix = "reputation.gating")
data class ReputationGatingProperties(
    /** Kill switch. Off, nothing is gated — the band is a label again. */
    val enforce: Boolean = true,
    /** WARNING: the most a player may stake on one game. */
    val warningStakeCapUsd: BigDecimal = BigDecimal("10.00"),
    /** WARNING: how long a payout waits before it may auto-approve. */
    val warningPayoutDelay: Duration = Duration.ofHours(48),
    /** RESTRICTED: whether tournaments stay open. */
    val restrictedTournaments: Boolean = false,
    /** RESTRICTED: every payout waits for a human, whatever the amount. */
    val restrictedManualPayout: Boolean = true,
)
