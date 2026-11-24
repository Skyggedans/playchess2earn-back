package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Every threshold the fair-play detector uses.
 *
 * **These are priors, not calibration.** They are the shape of the model, chosen
 * so that no single signal can flag anyone; the numbers themselves have to be
 * fitted against this platform's own honest population before a case is opened
 * on them. Run in shadow mode — reports written, `tribunal.autodetect.enabled`
 * off — until that distribution is in hand.
 *
 * Every nested type carries a default. A nested class without one silently binds
 * to nothing, which would replace a tuned threshold with a zero.
 */
@ConfigurationProperties(prefix = "fairplay")
data class FairPlayProperties(
    val enabled: Boolean = true,
    /**
     * Bumped whenever a threshold or the difficulty model changes.
     *
     * Reports are only ever aggregated with others at the same version: a score
     * from before a model change does not mean the same thing as one after it.
     */
    val modelVersion: Int = 1,
    val variants: List<GameVariant> = listOf(GameVariant.CLASSIC),
    val stakedOnly: Boolean = true,
    val sweepRate: Duration = Duration.ofMinutes(30),
    val sweepBatch: Int = 50,
    /** How far back the sweep looks for analysed rounds it has not scored yet. */
    val sweepWindow: Duration = Duration.ofDays(30),
    /** Cap on the per-ply detail kept for the moderator chart. */
    val detailsMaxPlies: Int = 200,
    /** Below this the game says nothing; the report is written as insufficient. */
    val minScoredPlies: Int = 20,
    /** No score at all unless this many signals could be computed. */
    val minSignals: Int = 3,
    val difficulty: DifficultyProperties = DifficultyProperties(),
    val timing: TimingProperties = TimingProperties(),
    val match: MatchProperties = MatchProperties(),
    val consistency: ConsistencyProperties = ConsistencyProperties(),
    val baseline: BaselineProperties = BaselineProperties(),
    val context: ContextProperties = ContextProperties(),
    val fusion: FusionProperties = FusionProperties(),
    val autodetect: AutoDetectProperties = AutoDetectProperties(),
    /** Fair-play consent (EG-825). */
    val consent: FairPlayConsentProperties = FairPlayConsentProperties(),
)

/**
 * The consent version in force (EG-825). Version 1 covers what is live today:
 * move telemetry, statistical analysis of paid play and payouts after a
 * fair-play review — not a camera. Bump it when the system starts collecting
 * something a player has not agreed to; every older grant then reads as none,
 * and paid modes close until the player accepts the new text.
 */
data class FairPlayConsentProperties(
    val currentVersion: Int = 1,
)

/**
 * The difficulty proxy.
 *
 * The correct measure of a position's difficulty is how many moves were nearly
 * as good as the best one — which needs MultiPV, and the engine exposes only a
 * single line. What is left is branching (exact), how decided the position is
 * (exact), and how volatile the evaluation is around the ply (noisy, because a
 * 300ms search jitters by tens of centipawns on its own — hence the smallest
 * weight, and zero is a legitimate setting).
 */
data class DifficultyProperties(
    val branchingSaturation: Int = 35,
    val decidedCp: Int = 600,
    val sharpnessWindowPlies: Int = 3,
    val sharpnessScaleCp: Int = 150,
    /** Opening plies discounted — book knowledge is not calculation. */
    val bookPlies: Int = 16,
    val bookRampPlies: Int = 8,
    val weightBranching: Double = 0.40,
    val weightBalance: Double = 0.35,
    val weightSharpness: Double = 0.25,
    val criticalThreshold: Double = 0.55,
    val obviousThreshold: Double = 0.25,
)

/**
 * Think time against position difficulty.
 *
 * Restricted to the slow speeds: in bullet and blitz the clock dictates the
 * pace, not the position, so an honest player's correlation is near zero there
 * and the signal would accuse everybody.
 */
data class TimingProperties(
    val speeds: List<Speed> = listOf(Speed.RAPID, Speed.CLASSICAL, Speed.CORRESPONDENCE),
    val minPlies: Int = 20,
    val thinkFloorMs: Long = 100,
    val thinkCapMs: Long = 120_000,
    /** Plies played under this much clock are dropped — panic is not deliberation. */
    val panicClockMs: Int = 10_000,
    val expectedRho: Double = 0.25,
    val floorRho: Double = -0.25,
    val expectedLogCv: Double = 0.45,
    /** Fraction of longest thinks examined for the "paused on an obvious move" tell. */
    val inversionDecile: Double = 0.10,
    val weightRho: Double = 0.45,
    val weightCv: Double = 0.30,
    val weightInversion: Double = 0.25,
)

/**
 * First-line agreement on positions that were actually hard.
 *
 * Scored as a binomial z against what the player's rating predicts, never as a
 * raw rate: it is the small-sample inflation of a raw average that makes the
 * rule this replaces dangerous — three short wins on opponent blunders can
 * carry a 92% average.
 */
data class MatchProperties(
    val minCriticalPlies: Int = 12,
    /** Absorbs transpositions and genuinely equal alternatives. */
    val cpLossTolerance: Int = 10,
    val baseRating: Int = 1500,
    val baseCriticalMatch: Double = 0.34,
    val matchSlopePer100: Double = 0.035,
    val matchFloor: Double = 0.20,
    val matchCeiling: Double = 0.75,
    val zSaturation: Double = 4.0,
)

/** Flatness across the game, and the absence of decay under clock pressure. */
data class ConsistencyProperties(
    val minPhasePlies: Int = 8,
    val expectedPhaseAcplCv: Double = 0.50,
    /** Below this share of the base clock counts as playing under pressure. */
    val pressureClockRatio: Double = 0.25,
    val minPressurePlies: Int = 6,
    val expectedDegradation: Double = 0.60,
)

/**
 * Distance from the player's own past.
 *
 * A new account has no past, so this term is null there — which is exactly the
 * population a cheater starts from, and a real limit of the design rather than
 * something the thresholds can fix.
 */
data class BaselineProperties(
    val windowGames: Int = 20,
    val minGames: Int = 8,
    /** Floors the denominator so a coincidentally tight history cannot manufacture a z. */
    val minSd: Double = 3.0,
    val zSaturation: Double = 3.0,
    val baseAcpl: Int = 55,
    val acplSlopePer100: Double = -3.5,
    val acplFloor: Int = 8,
    val acplCeiling: Int = 120,
)

/** Multiplies the fused score by how much the surrounding circumstances matter. */
data class ContextProperties(
    val stakeReference: Int = 50,
    val stakeBoost: Double = 0.25,
    val opponentBoost: Double = 0.15,
    val opponentScaleRating: Int = 300,
    /**
     * A recorded game is a mild discount, not an exoneration: the camera does not
     * see the screen the overlay is drawn on.
     */
    val recordedDelta: Double = -0.10,
    val minWeight: Double = 0.75,
    val maxWeight: Double = 1.50,
)

/**
 * How the four signals combine.
 *
 * The largest single weight is below the per-game floor by construction, so no
 * one metric can flag a player on its own — corroboration across signal
 * families is structural, not a policy anyone can forget to apply.
 */
data class FusionProperties(
    val weightTiming: Double = 0.30,
    val weightMatch: Double = 0.35,
    val weightConsistency: Double = 0.15,
    val weightBaseline: Double = 0.20,
)

/** When a run of games is bad enough to be worth a human's time. */
data class AutoDetectProperties(
    val windowGames: Int = 6,
    val minScoredGames: Int = 4,
    val perGameRiskFloor: Double = 0.55,
    val sustainedGames: Int = 3,
    val openCaseRisk: Double = 0.62,
    /** Drops the single worst game — one brilliant night is not a pattern. */
    val dropHighest: Boolean = true,
    /** Refuse to average scores produced by different engine builds or settings. */
    val requireUniformEngine: Boolean = true,
)
