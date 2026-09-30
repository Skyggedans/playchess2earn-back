package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.chess.GameVariant
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Post-game analysis of concluded rounds, run without anyone asking for it.
 *
 * The on-demand path ([GameAnalysisService.getAnalysis]) only ever analyses a
 * game somebody opened, which makes it useless as a fair-play input: the games
 * worth studying are exactly the ones nobody reports. This block runs the same
 * pass off the back of the game ending.
 *
 * Everything here is additionally gated by `analysis.enabled` — with the engine
 * switched off nothing is enqueued.
 */
@ConfigurationProperties(prefix = "analysis.auto")
data class AnalysisAutoProperties(
    /** Kill switch for the automation alone; leaves the live eval bar running. */
    val enabled: Boolean = true,
    /** Casual games are not worth engine time — no stake, no incentive to cheat. */
    val stakedOnly: Boolean = true,
    /** Too short to say anything about a player. */
    val minPlies: Int = 10,
    /** Variants the automatic pass covers at all. */
    val variants: List<GameVariant> = listOf(GameVariant.CLASSIC),
    /**
     * Variants whose positions may be rebuilt by replay rather than read from
     * `position_evaluations`.
     *
     * CHESS_960 is left out: it starts from a shuffled back rank that a fresh
     * `LichessGame` would not reproduce. Crazyhouse is in: the hands follow
     * from the moves, and the replay puts every drop back from its UCI.
     */
    val replayVariants: List<GameVariant> = listOf(GameVariant.CLASSIC, GameVariant.CRAZY_HOUSE),
    /** Stop retrying a round that keeps failing. */
    val maxAttempts: Int = 3,
    /** How long a FAILED round waits before the sweep tries it again. */
    val retryAfter: Duration = Duration.ofHours(1),
    val sweepRate: Duration = Duration.ofMinutes(15),
    /** Rounds enqueued per sweep — the brake on flooding the engine pool. */
    val sweepBatch: Int = 20,
    /** How far back the sweep looks for rounds that were never analysed. */
    val backfillWindow: Duration = Duration.ofDays(30),
)
