package com.playchess2earn.chess.tribunal.dto

import com.playchess2earn.chess.tribunal.TribunalCaseType
import com.playchess2earn.chess.tribunal.Verdict
import com.playchess2earn.chess.tribunal.VoteChoice
import java.math.BigDecimal

/** An open case as shown in the tab: accused masked, blind (only sealed-vote
 *  counts), with per-viewer review flags. [closesAt] is epoch millis. */
data class TribunalCaseDto(
    val id: Long,
    val type: TribunalCaseType,
    val title: String,
    val stake: BigDecimal?,
    val accusedMasked: String,
    val evidence: String?,
    val votesIn: Int,
    val votesNeeded: Int,
    val closesAt: Long,
    val canReview: Boolean,
    val hasVoted: Boolean,
)

/** One reviewer's public entry in a resolved case's panel. */
data class TribunalPanelistDto(
    val nickname: String,
    val accuracyPct: Int?,
    val vote: VoteChoice,
    val rationale: String,
)

/** A resolved case in the public archive: accused revealed, full panel. */
data class TribunalResolvedCaseDto(
    val id: Long,
    val type: TribunalCaseType,
    val title: String,
    val accused: String,
    val resolvedAt: Long,
    val verdict: Verdict,
    val penaltySummary: String,
    /**
     * The public summary of why a case was opened, verbatim.
     *
     * **Must stay free of figures.** This is rendered on public endpoints, so an
     * auto-detected case that named its own rates and thresholds would tell a
     * cheater exactly what to stay under. The detector's actual measurements go
     * to the assigned panel through `GET /tribunal/cases/{caseId}/dossier`
     * instead, and a test fails the build if a digit appears here.
     *
     * Discloses nothing new: [TribunalCaseDto.evidence] is already public on
     * `GET /tribunal/cases`.
     */
    val evidence: String? = null,
    /**
     * The single game the case links to, when it has one. Often null —
     * auto-detected engine cases pass `gameId = null`.
     */
    val gameId: String? = null,
    val agree: Int,
    val total: Int,
    val panel: List<TribunalPanelistDto>,
)

/** The current user's have/need standing against the moderator requirements. */
data class EligibilityDto(
    val reputationHave: Int,
    val reputationNeed: Int,
    val gamesHave: Int,
    val gamesNeed: Int,
    val accountAgeMonthsHave: Int,
    val accountAgeMonthsNeed: Int,
    val meetsAll: Boolean,
)

/** The current user's moderator status + eligibility. Fine-pool earnings are
 *  informational only (no money module) and rendered as static copy client-side. */
data class TribunalModeratorStatusDto(
    val isModerator: Boolean,
    val accuracyPct: Int?,
    val reviewedCount: Int?,
    val eligibility: EligibilityDto,
)

/** POST body for sealing a vote. */
data class CastVoteRequest(
    val choice: VoteChoice,
    val rationale: String,
)
