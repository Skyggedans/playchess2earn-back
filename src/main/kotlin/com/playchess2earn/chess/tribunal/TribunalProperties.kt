package com.playchess2earn.chess.tribunal

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** Case voting parameters. */
@ConfigurationProperties(prefix = "tribunal")
data class TribunalProperties(
    val votingWindow: Duration = Duration.ofHours(48),
    val panelSize: Int = 5,
    val verdictThreshold: Int = 4,
    val opponentExclusionWindow: Duration = Duration.ofDays(90),
    val minRationaleChars: Int = 20,
    /** Days a [TribunalLockPolicy.TEMPORARY] account lock stands for. */
    val temporaryLockDays: Long = 30,
)

/** Requirements to become a moderator (checked live; the role is the membership). */
@ConfigurationProperties(prefix = "tribunal.moderator")
data class TribunalModeratorProperties(
    val minReputation: Int = 90,
    val minGames: Int = 500,
    val minAccountAgeMonths: Int = 6,
)

/**
 * When the auto-detector may open an engine-assistance case.
 *
 * The evidence thresholds themselves live under `fairplay.autodetect` — this
 * block is only about how often to look and how much of a panel's time a single
 * scan may claim.
 */
@ConfigurationProperties(prefix = "tribunal.autodetect")
data class TribunalAutoDetectProperties(
    /**
     * **Off until the detector is calibrated.**
     *
     * `fairplay`'s thresholds ship as priors — the shape of the model, not
     * numbers fitted to this platform's players. Reports are written either way,
     * so the honest-population distribution can be read from live data first.
     * Turning this on before that means accusing real people on guesses.
     */
    val enabled: Boolean = false,
    val checkRate: Duration = Duration.ofHours(6),
    /** Moderator throughput is the real limit on enforcement, so cap the intake. */
    val maxCasesPerScan: Int = 10,
    /**
     * How long an acquittal stands before the same player can be re-accused.
     *
     * Without it a NOT_GUILTY verdict buys nothing: the same games are still the
     * player's most recent ones, so the next scan re-accuses them on identical
     * evidence, forever.
     */
    val reopenCooldown: Duration = Duration.ofDays(30),
    /** A markedly worse picture than the one they were cleared on reopens it early. */
    val reopenRisk: Double = 0.80,
    /**
     * Aggregate risk at which a payout waits for a human instead of
     * auto-approving.
     *
     * Below the case threshold on purpose: the detector wakes on a schedule, so
     * without this a run heading towards a case can simply be cashed out in the
     * hours before the next scan. Nothing is rejected or frozen — the request
     * only stops approving itself.
     */
    val holdRisk: Double = 0.55,
)
