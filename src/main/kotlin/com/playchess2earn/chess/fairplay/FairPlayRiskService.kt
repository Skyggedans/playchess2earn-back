package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.springframework.stereotype.Service
import java.util.Date

/**
 * What a run of games says about one player.
 *
 * [publicEvidence] is deliberately coarse. `TribunalCase.evidence` is rendered
 * verbatim on public endpoints, so anything specific here is a tuning oracle: a
 * cheater who can read "engine match 96% across 4 games" knows exactly what to
 * stay under. Moderators get the detail through the dossier instead.
 */
data class FairPlayAssessment(
    val nickname: String,
    val qualifies: Boolean,
    val aggregateRisk: Double,
    val gamesConsidered: Int,
    val gamesOverFloor: Int,
    val gameIds: List<String>,
    val publicEvidence: String,
    /** The round of each game in [gameIds], in the same order: a case is about a round (EG-489). */
    val roundNumbers: List<Int> = emptyList(),
)

/**
 * Aggregates per-game reports into a view of a player, and says whether that
 * view is worth a human's time.
 *
 * Three guards sit between a bad game and an accusation, and they exist because
 * the rule this replaces had none of them: enough comparable games to mean
 * anything, the single worst game discarded, and a floor several of them must
 * clear. Someone who has one extraordinary night is not a pattern.
 */
@Service
class FairPlayRiskService(
    private val reportRepository: FairPlayReportRepository,
    private val properties: FairPlayProperties,
    private val antiCheat: AntiCheatProperties,
) {
    /**
     * Whether this service may say anything that leads to an action.
     *
     * Both callers of [assess] are consequential — the tribunal scan opens cases
     * from it and the payout hold withholds money from it — so the switches are
     * checked here, at the source, rather than trusted to every caller.
     */
    private val isOn: Boolean get() = antiCheat.enabled && properties.enabled

    /** Players with a fresh scored staked game — the detector's candidate set. */
    fun candidates(since: Date): List<String> = if (!isOn) emptyList() else reportRepository.findRecentlyScoredNicknames(since)

    /**
     * The reading, for anything that will act on it. Null while switched off.
     */
    fun assess(nickname: String): FairPlayAssessment? = if (!isOn) null else compute(nickname)

    /**
     * The same reading, for a human who is looking at stored evidence.
     *
     * Deliberately **not** gated. A moderator votes on an open case using this;
     * routing it through the action gate meant that switching the detector off
     * mid-case silently emptied the aggregate while the per-game rows kept
     * rendering — a panel would have seen "risk: —, games considered: 0" beside
     * six scored games and had no way to know which of those was the truth.
     *
     * Recomputing rather than hiding is right here: the reports are already on
     * disk, the switch's promise is that they stay readable, and an aggregate of
     * numbers a human is already being shown is not a new accusation.
     */
    fun review(nickname: String): FairPlayAssessment? = compute(nickname)

    /**
     * Whether an open paid-puzzle report holds [userId]'s payouts (EG-818):
     * written over the puzzle score's threshold, lifted when a person clears
     * it or its hold runs out. Behind the same switches as [assess].
     */
    fun isHeldForPuzzles(userId: Long): Boolean = isOn && reportRepository.existsPuzzleHold(userId, Date())

    private fun compute(nickname: String): FairPlayAssessment? {
        val config = properties.autodetect

        val comparable =
            comparableWindow(reportRepository.findTop24ByNicknameAndStakedTrueOrderByCreatedAtDesc(nickname))

        if (comparable.size < config.minScoredGames) return null

        val risks = comparable.mapNotNull { it.risk }

        if (risks.size < config.minScoredGames) return null

        val aggregate =
            if (config.dropHighest) {
                Statistics.meanDroppingHighest(risks)
            } else {
                Statistics.mean(risks)
            } ?: return null

        val overFloor = risks.count { it >= config.perGameRiskFloor }

        val qualifies =
            aggregate >= config.openCaseRisk && overFloor >= config.sustainedGames

        return FairPlayAssessment(
            nickname = nickname,
            qualifies = qualifies,
            aggregateRisk = aggregate,
            gamesConsidered = comparable.size,
            gamesOverFloor = overFloor,
            gameIds = comparable.map { it.gameId },
            publicEvidence = publicEvidence(),
            roundNumbers = comparable.map { it.roundNumber },
        )
    }

    /**
     * The most recent window of reports that can honestly be compared.
     *
     * Anchored on the newest report: an engine upgrade or a model change shifts
     * every measurement at once, so averaging across one would look exactly like
     * a player who suddenly improved.
     */
    private fun comparableWindow(reports: List<FairPlayReport>): List<FairPlayReport> {
        val scored = reports.filter { !it.insufficient && it.risk != null }
        val newest = scored.firstOrNull() ?: return emptyList()

        val window =
            if (properties.autodetect.requireUniformEngine) {
                scored.filter {
                    it.engine == newest.engine &&
                        it.engineVersion == newest.engineVersion &&
                        it.moveTimeMs == newest.moveTimeMs &&
                        it.modelVersion == newest.modelVersion
                }
            } else {
                scored.filter { it.modelVersion == newest.modelVersion }
            }

        return window.take(properties.autodetect.windowGames)
    }

    /**
     * Publication-safe wording: no rate, no threshold, no window size, no
     * correlation — nothing a cheater could tune against.
     *
     * Pinned by a test that fails the build if a digit ever appears here.
     */
    private fun publicEvidence(): String =
        "Automated fair-play review flagged this account's recent staked games. " +
            "The technical breakdown is available to the assigned review panel."
}
