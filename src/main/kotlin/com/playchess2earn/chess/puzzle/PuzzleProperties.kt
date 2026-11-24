package com.playchess2earn.chess.puzzle

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal
import java.time.Duration

/**
 * Everything about how puzzles are selected, scored and paid for.
 *
 * The terms of a session are copied onto the session row when it starts, so
 * changing anything here never retroactively alters what a running session pays.
 */
@ConfigurationProperties(prefix = "puzzle")
data class PuzzleProperties(
    /**
     * Module-local kill switch for staked modes, ANDed with `money.enforce`.
     * Both must be on before a paid mode is offered — the production default for
     * `money.enforce` is false, and showing "escrowed stake · instant payout"
     * while nothing actually moves would be a lie in the interface.
     */
    val paidModesEnabled: Boolean = false,
    /** Half-width of the rating band puzzles are drawn from. */
    val ratingBand: Int = 200,
    /** Hard bounds of the bank, used to clamp the band at the extremes. */
    val minRating: Int = 600,
    val maxRating: Int = 2400,
    /**
     * How many candidates to over-fetch per puzzle wanted. The seen-set and the
     * already-solved rule both thin the result, so asking for exactly what is
     * needed would routinely come back short.
     */
    val overfetchFactor: Int = 4,
    /** How many recently-served puzzle ids to remember per user in Redis. */
    val seenCap: Long = 2000,
    val seenTtl: Duration = Duration.ofDays(30),
    /**
     * Slack added to a session deadline before a submit is rejected as late.
     * Network jitter must not cost a player the puzzle they solved in time.
     */
    val grace: Duration = Duration.ofMillis(1500),
    /**
     * What a hint costs. Zero on purpose: charging a losing player mid-session is
     * an in-play upsell, and it would move money outside the session's escrow.
     * A hint is paid for in score instead — see [hintPointsFactor].
     */
    val hintCost: BigDecimal = BigDecimal.ZERO,
    /** Share of the points a hinted solve still earns, in basis points. */
    val hintPointsFactor: Int = 5000,
    /** Base points for a solve, before the combo multiplier. */
    val basePoints: Int = 1,
    /** Ceiling on the combo multiplier, so a long run cannot run away. */
    val maxComboBonus: Int = 4,
    /** Per-mode terms. Absent from the map means the mode is not offered. */
    val modes: Map<PuzzleMode, PuzzleModeProperties> = defaultModes(),
    val import: PuzzleImportProperties = PuzzleImportProperties(),
    /** The paid-puzzle fair-play score (EG-818). */
    val fairPlay: PuzzleFairPlayProperties = PuzzleFairPlayProperties(),
    /** The review paid winnings wait in before they are credited (EG-824). */
    val review: PuzzleReviewProperties = PuzzleReviewProperties(),
) {
    fun modeOrNull(mode: PuzzleMode): PuzzleModeProperties? = modes[mode]

    companion object {
        /**
         * Stakes and rakes follow the design mockup, with two deliberate
         * departures called out where they matter for a real-money product:
         * Rush ships with a non-zero rake and a rating-scaled target rather than
         * the mockup's flat "10 solves at 2.4x, rake 0", which a strong player
         * sitting in a low band clears almost every time.
         */
        private fun defaultModes(): Map<PuzzleMode, PuzzleModeProperties> =
            mapOf(
                PuzzleMode.FREE to
                    PuzzleModeProperties(
                        seats = 1,
                        stakes = emptyList(),
                        rakeBps = 0,
                    ),
                PuzzleMode.RUSH to
                    PuzzleModeProperties(
                        seats = 1,
                        stakes = listOf(BigDecimal("5"), BigDecimal("10"), BigDecimal("20")),
                        rakeBps = 600,
                        durationSecs = 180,
                        targetSolves = 10,
                        multiplierBps = 24000,
                        maxMisses = 3,
                        dailyPayoutCap = BigDecimal("200"),
                    ),
                PuzzleMode.DUEL to
                    PuzzleModeProperties(
                        seats = 2,
                        stakes = listOf(BigDecimal("5"), BigDecimal("10"), BigDecimal("25"), BigDecimal("50")),
                        rakeBps = 1000,
                    ),
                PuzzleMode.RACE to
                    PuzzleModeProperties(
                        seats = 6,
                        stakes = listOf(BigDecimal("5"), BigDecimal("10"), BigDecimal("25")),
                        rakeBps = 800,
                        durationSecs = 90,
                        splitBps = listOf(5000, 3000, 2000),
                    ),
                PuzzleMode.TOURNAMENT to
                    PuzzleModeProperties(
                        seats = 24,
                        stakes = listOf(BigDecimal("3"), BigDecimal("5"), BigDecimal("10")),
                        rakeBps = 1200,
                        durationSecs = 180,
                        splitBps = listOf(4000, 2500, 1500, 1000, 1000),
                    ),
            )
    }
}

/** The terms of one mode. */
data class PuzzleModeProperties(
    val seats: Int = 1,
    val stakes: List<BigDecimal> = emptyList(),
    val rakeBps: Int = 0,
    val durationSecs: Int? = null,
    val targetSolves: Int? = null,
    val multiplierBps: Int? = null,
    val maxMisses: Int? = null,
    /** How a ranked field's pot is split, in basis points, best rank first. */
    val splitBps: List<Int> = emptyList(),
    /** Per-user, per-day ceiling on payouts from this mode. */
    val dailyPayoutCap: BigDecimal? = null,
    /** How long a matched mode waits for its field before refunding. */
    val matchTimeout: Duration = Duration.ofSeconds(45),
)

/**
 * Bulk import of the Lichess open puzzle database. Inert unless [enabled] — the
 * bank is otherwise the ~200-puzzle seed migration, which is enough for dev, CI
 * and a fresh deploy to never be empty.
 */
data class PuzzleImportProperties(
    val enabled: Boolean = false,
    /** Path to the decompressed `lichess_db_puzzle.csv`. */
    val source: String = "",
    /**
     * Filters applied while streaming. A curated ~300-400k subset beats all six
     * million: ratings below these play counts are not well calibrated, and the
     * tail buys nothing but a heavier index and seen-set.
     */
    val minNbPlays: Int = 500,
    val minPopularity: Int = 90,
    val maxRatingDev: Int = 100,
    val batchSize: Int = 5000,
)

/**
 * The paid-puzzle fair-play score (EG-818).
 *
 * Conservative on purpose: no single signal reaches [reportRisk], and the
 * client's telemetry and stopwatch together cannot either — a report needs
 * the server's own measurements, a solve rate far above the rating AND a flat
 * fast pace on hard puzzles. A report is evidence and a payout hold, never a
 * sanction; the sanction is a Tribunal's.
 */
data class PuzzleFairPlayProperties(
    val enabled: Boolean = true,
    /** The rolling window: at most this many paid settled attempts… */
    val windowAttempts: Int = 60,
    /** …from at most this far back. */
    val window: Duration = Duration.ofDays(30),
    /** Below this many attempts the statistical signals are not computed. */
    val minAttempts: Int = 20,
    /** At or above this the session writes a fairplay report and holds payouts. */
    val reportRisk: Int = 70,
    /** How long such a report holds withdrawals unless a person clears it first. */
    val holdFor: Duration = Duration.ofDays(14),
    /** Solve-rate z-score that starts to count, and the one that counts in full. */
    val solveZFloor: Double = 2.0,
    val solveZFull: Double = 5.0,
    /** A puzzle this far above the player's rating is a hard one. */
    val hardMargin: Int = 200,
    /** Hard clean solves needed before their pace is judged. */
    val minHardSolves: Int = 5,
    /** Median time per solver move on hard puzzles: harmless at or above [humanMoveMs], full marks at [engineMoveMs]. */
    val humanMoveMs: Long = 6_000,
    val engineMoveMs: Long = 1_500,
    /** A client stopwatch this far from the server's counts as drift. */
    val driftMs: Long = 5_000,
    /** Attempts with telemetry needed before its shares are judged. */
    val minTelemetryAttempts: Int = 5,
)

/**
 * The review paid puzzle winnings wait in (EG-824). Human review only scales
 * with the automatic check doing most of the work: a payout below both
 * thresholds is credited on the next tick, anything else waits for an admin.
 */
data class PuzzleReviewProperties(
    /** Credited automatically only at or below this amount of winnings. */
    val autoCreditMax: BigDecimal = BigDecimal("50"),
    /** …and only with a fair-play reading below this. */
    val autoCreditMaxRisk: Int = 40,
    /** How often the automatic check runs. */
    val autoCreditEvery: Duration = Duration.ofMinutes(1),
    /** At most this many payouts per tick. */
    val batch: Int = 100,
)
