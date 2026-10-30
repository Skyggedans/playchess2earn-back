package com.playchess2earn.chess.tribunal

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/** Case voting parameters. */
@ConfigurationProperties(prefix = "tribunal")
data class TribunalProperties(
    /**
     * How long a panel has. Stamped onto `closes_at` at open, so changing it
     * never moves a case already in flight.
     *
     * 72 hours because that is what the appeal screen promises in writing
     * ("Answer within 72 hours"), and the two must not disagree — the design and
     * the code had drifted 24 hours apart.
     */
    val votingWindow: Duration = Duration.ofHours(72),
    val panelSize: Int = 5,
    val verdictThreshold: Int = 4,
    val opponentExclusionWindow: Duration = Duration.ofDays(90),
    val minRationaleChars: Int = 20,
    /** Days a [TribunalLockPolicy.TEMPORARY] account lock stands for. */
    val temporaryLockDays: Long = 30,
    /**
     * How long after a GUILTY verdict the accused may still appeal.
     *
     * An appeal is a re-hearing, not an indefinite right of reply: a panel drawn
     * a year later is judging games nobody remembers, and the reviewer pool has
     * turned over. Long enough that somebody who was away for a fortnight is not
     * shut out.
     */
    val appealWindow: Duration = Duration.ofDays(14),
    /**
     * The floor on an appeal statement, in characters.
     *
     * Higher than [minRationaleChars] on purpose. A reviewer's rationale explains
     * a vote to people who have already read the case; an appeal has to give five
     * strangers something they did not have, and "I didn't cheat" is not that.
     */
    val minStatementChars: Int = 40,
    /**
     * One-off amnesty: cases resolved before this instant stay appealable
     * regardless of [appealWindow].
     *
     * Without it, the day appeals ship, not one already-decided case can be
     * appealed — including every permanent lock currently in force, whose only
     * documented way out has always been "a successful appeal". Set it to the
     * deploy time in config, leave it null once the backlog has drained.
     */
    val appealGraceUntil: Instant? = null,
    /**
     * How long an ESCALATED case waits for a human before the sweeper drains it.
     *
     * ZERO by default, which is honest: there is no staff queue, no admin
     * endpoint and no notification behind an escalation, so a case sent there
     * waits forever. Until one exists, a split panel means the accusation did not
     * carry, and saying so within a tick is better than a status with no exit
     * that also holds the player's payouts. The knob is here for the day a queue
     * appears.
     */
    val escalationGrace: Duration = Duration.ZERO,
    /** How often the timeout sweeper looks for cases past their term. */
    val timeoutSweepRate: Duration = Duration.ofMinutes(5),
)

/** Requirements to become a moderator (checked live; the role is the membership). */
@ConfigurationProperties(prefix = "tribunal.moderator")
data class TribunalModeratorProperties(
    val minReputation: Int = 90,
    val minGames: Int = 500,
    val minAccountAgeMonths: Int = 6,
    /** Questions in one calibration sitting. */
    val calibrationQuestions: Int = 8,
    /** How many of them have to be right. */
    val calibrationPassMark: Int = 6,
    /**
     * How long a sitting stays open.
     *
     * Stamped onto the session at start, so changing this never moves the clock
     * on a test already in flight.
     */
    val calibrationWindow: Duration = Duration.ofMinutes(30),
    /** How long after a failed attempt before another may be started. */
    val calibrationCooldown: Duration = Duration.ofDays(7),
    /**
     * The good-faith bond, in USD.
     *
     * 20.00 because that is the figure the client already promises in writing
     * ("Good-faith bond of \$20 (refundable)"). Both this and
     * [bondReturnAccuracyPct] ship on the DTO so the copy interpolates them
     * rather than restating them — config and published sentence drifting apart
     * is the failure [TribunalProperties.votingWindow] records having already
     * happened once.
     */
    val bondUsd: BigDecimal = BigDecimal("20.00"),
    /** Retire at or above this accuracy and the bond comes back in full. */
    val bondReturnAccuracyPct: Int = 70,
    /**
     * The fine a confirmed case charges the convicted account, as a percentage
     * of the stake they took off their opponent — and the whole of the pool the
     * panel is paid from (EG-667).
     *
     * 20% because it has to be worth a reviewer's evening without being a
     * second punishment: on this platform's typical staked board it puts a few
     * tens of cents in front of each of five people for reading one case, and
     * it is charged only out of what is left after the victim has been repaid
     * in full. Every cent of it is credited back out as `MODERATOR_FEE`; the
     * house keeps none.
     *
     * Published nowhere yet, deliberately: the copy promises "a share of
     * confirmed-case fines" without naming a number, and naming one on the
     * screen would be a second place for this to drift from.
     */
    val finePct: Int = 20,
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
