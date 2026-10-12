package com.playchess2earn.chess.collusion

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Thresholds for collusion detection.
 *
 * **Priors, not calibration** — the same discipline as `FairPlayProperties`.
 * They are the shape of the model, chosen so that no single signal can accuse
 * anybody; the numbers themselves have to be fitted against this platform's own
 * population before a finding is allowed to open a case. Findings are written
 * either way, which is what makes that possible.
 *
 * Every nested class carries a default. One without it silently binds to
 * nothing, which would replace a tuned threshold with a zero.
 */
@ConfigurationProperties(prefix = "collusion")
data class CollusionProperties(
    val enabled: Boolean = true,
    /** Bumped whenever a threshold changes; findings are only compared within a version. */
    val modelVersion: Int = 1,
    val scanRate: Duration = Duration.ofHours(6),
    /** How far back a scan looks for rounds it has not judged yet. */
    val window: Duration = Duration.ofDays(14),
    val scanBatch: Int = 500,
    val resign: ResignProperties = ResignProperties(),
    val link: LinkProperties = LinkProperties(),
    val pair: PairProperties = PairProperties(),
)

/**
 * Win-trading between a pair of accounts.
 *
 * The weights are arranged so that the play-quality term dominates and nothing
 * else can carry a pair on its own. That is deliberate: every other symptom here
 * — many boards, high concentration, a lopsided score, choosing each other by
 * name — is also what two friends who enjoy playing each other produce.
 */
data class PairProperties(
    val minBoards: Int = 6,
    /**
     * Separate lobby rows the boards must span.
     *
     * Without it, one long rematch session in which somebody tilted is a
     * qualifying pair. After the play-quality gate this is the most valuable
     * guard in the set.
     */
    val minDistinctGames: Int = 2,
    val minConcentration: Double = 0.25,
    val minResultZ: Double = 2.0,
    /** The hard gate: below this the pair cannot qualify however bad it looks. */
    val minThrowZ: Double = 1.0,
    val openCaseRisk: Double = 0.65,
    val weightThrow: Double = 0.30,
    val weightAsymmetry: Double = 0.20,
    val weightConcentration: Double = 0.15,
    val weightMoney: Double = 0.15,
    val weightSelection: Double = 0.10,
    val weightLink: Double = 0.05,
    val weightBoards: Double = 0.05,
    // Where each raw measurement stops looking ordinary and starts looking bad.
    val throwZAtZero: Double = 1.0,
    val throwZAtOne: Double = 3.0,
    val resultZAtZero: Double = 1.5,
    val resultZAtOne: Double = 4.0,
    val concentrationAtZero: Double = 0.20,
    val concentrationAtOne: Double = 0.60,
    val netFlowAtZero: Double = 0.30,
    val netFlowAtOne: Double = 0.80,
    val challengeAtZero: Double = 0.20,
    val challengeAtOne: Double = 0.80,
    /** Boards used for the dumper's own baseline before the z means anything. */
    val minBaselineRounds: Int = 4,
    /** Pairs examined per scan — the brake on a busy window. */
    val maxPairsPerScan: Int = 200,
)

/**
 * The account-link graph.
 *
 * Weights are combined with **noisy-OR** (`1 − Π(1 − wᵢ)`), never a sum. A sum
 * lets four 0.15 same-network-address edges reach a 0.60 floor — which is
 * precisely the carrier-grade-NAT false positive the design exists to avoid.
 * Noisy-OR over those four gives 0.478, still short, while a genuine payout
 * address links on its own.
 */
data class LinkProperties(
    /** Combined weight at which two accounts are treated as one person. */
    val floor: Double = 0.60,
    val weightWithdrawalToAddress: Double = 0.80,
    val weightDepositFromAddress: Double = 0.55,
    val weightSessionIpUa: Double = 0.35,
    val weightSessionIp: Double = 0.15,
    val weightReferral: Double = 0.10,
    val weightDevice: Double = 0.70,
    /**
     * Accounts sharing a payout address before it is treated as infrastructure.
     *
     * Low, because an exchange deposit address belongs to one customer. A
     * destination used by more people than this is a service, not a person.
     */
    val maxDegreeToAddress: Int = 3,
    /**
     * Accounts sharing a funding address before it is treated as infrastructure.
     *
     * Higher than the payout threshold and still far below reality: an exchange
     * hot wallet is the sender for thousands, which is exactly why this source
     * cannot link on its own.
     */
    val maxDegreeFromAddress: Int = 4,
    /**
     * Accounts sharing one network address and browser string before it is
     * treated as infrastructure (EG-543).
     *
     * One office's standard laptop image, or a campus behind one NAT, puts
     * dozens of honest people on the same pair. Above this no pair is written
     * at all: N accounts would otherwise make N(N−1)/2 of them.
     */
    val maxDegreeSessionIpUa: Int = 5,
    /**
     * Accounts sharing one network address before it is infrastructure (EG-543).
     *
     * Higher than the browser-string ceiling because a household or a small
     * office shares an address legitimately; a carrier's NAT puts thousands
     * behind one, and 1194 accounts on the EG-503 stand's gateway made 712k
     * pairs and a scan that ran for over fifteen minutes.
     */
    val maxDegreeSessionIp: Int = 10,
    /** Shared values written per transaction, so no transaction ever spans the whole graph. */
    val writeBatch: Int = 200,
    /**
     * Beyond this a component is not a person's set of accounts.
     *
     * A real ring is small. Two hundred linked accounts means an infrastructure
     * address slipped the degree filter, and the honest response is to refuse to
     * derive anything from it rather than to accuse everybody in it.
     */
    val maxClusterSize: Int = 25,
)

/**
 * Giving up a game from a winning position.
 *
 * Nobody resigns a piece up by accident, which is what makes this the strongest
 * per-game signal available — and why the threshold is deliberately coarse.
 */
data class ResignProperties(
    /**
     * How far ahead the conceding player must be, in centipawns.
     *
     * A whole piece, not an edge. The live evaluation is a 150ms search, so only
     * its verdict on *who is better* is trustworthy; at ±300 that verdict is
     * essentially never wrong, and that is the only question being asked.
     */
    val minWinningCp: Int = 300,
    /**
     * Plies before a concession is worth judging.
     *
     * Resigning on move three is irritation, not collusion, and an opening
     * evaluation is book noise rather than a position.
     */
    val minPlies: Int = 12,
    /** Whether an agreed draw from a winning position is recorded as well. */
    val includeAgreedDraws: Boolean = true,
)
