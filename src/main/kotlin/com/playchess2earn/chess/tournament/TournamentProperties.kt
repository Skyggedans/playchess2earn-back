package com.playchess2earn.chess.tournament

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal
import java.time.Duration

/**
 * How tournaments are created, run and paid for.
 *
 * The terms of one tournament are copied onto its row when it is created, so
 * changing anything here never retroactively alters a scheduled or running
 * event — only the next one created.
 */
@ConfigurationProperties(prefix = "tournament")
data class TournamentProperties(
    /**
     * Module-local kill switch for money tournaments, ANDed with `money.enforce`.
     * Both must be on before a paid or funded event can be created — the
     * production default for `money.enforce` is false, and offering "prize fund
     * held in escrow" while nothing moves would be a lie in the interface.
     */
    val paidEnabled: Boolean = false,
    /** Default house cut of the entries, in basis points. 1200 = 12%. */
    val defaultRakeBps: Int = 1200,
    /** Default prize split, best place first, as CSV of basis points. */
    val defaultSplitBps: String = Tournament.DEFAULT_SPLIT_BPS,
    val minEntryFee: BigDecimal = BigDecimal("1"),
    val maxEntryFee: BigDecimal = BigDecimal("500"),
    val maxPrizeFund: BigDecimal = BigDecimal("100000"),
    /** Bounds on the arena window, in minutes. */
    val minDurationMins: Int = 10,
    val maxDurationMins: Int = 480,
    val minPlayers: Int = 2,
    val maxPlayers: Int = 1000,
    /**
     * The rating window an organizer may gate the field by, and the
     * reputation levels they may ask for. The wizard draws its slider and its
     * chips from these rather than from numbers of its own, so a change here
     * reaches the form without a release.
     */
    val ratingGateMin: Int = 600,
    val ratingGateMax: Int = 2800,
    val reputationLevels: List<Int> = listOf(0, 50, 80),
    /** How far ahead a tournament may be scheduled. */
    val maxLeadTime: Duration = Duration.ofDays(90),
    /** How soon a tournament may start — enough time for anyone to see it in the lobby. */
    val minLeadTime: Duration = Duration.ofMinutes(1),
    /** How many tournaments one organizer may create per rolling day. */
    val maxPerOrganizerPerDay: Int = 20,
    /**
     * How long boards already in flight may run after the arena clock hits zero.
     * Past this the pairing is scored VOID and settlement proceeds — a single
     * hung board must not hold a prize pool hostage.
     */
    val finishGrace: Duration = Duration.ofMinutes(3),
    /**
     * How many of a player's most recent opponents the pairer avoids repeating.
     * One is enough to stop the obvious back-to-back rematch without starving
     * pairing in a small field.
     */
    val rematchCooldown: Int = 1,
    /** How often the reconciliation sweep runs, in milliseconds. */
    val sweep: SweepProperties = SweepProperties(),
    /**
     * Salt for the page-visit key. Same trade the sponsor counter makes: the
     * hash collapses one device without keeping an address at rest, and two
     * people behind one NAT share a key — acceptable for a number that gates
     * nothing.
     */
    val visitorKeySalt: String = "pc2e-tournament-visits",
) {
    data class SweepProperties(
        val rateMs: Long = 300_000,
    )
}
