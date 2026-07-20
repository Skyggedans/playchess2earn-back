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
     * Verbatim, the evidence the panel saw — for auto-detected engine cases it
     * reads "Average engine match N% across M recent rated games"
     * ([com.playchess2earn.chess.tribunal.TribunalAutoDetectService]), the only
     * truthful source for the lockout screen's match figure. Discloses nothing
     * new: [TribunalCaseDto.evidence] is already public on `GET /tribunal/cases`.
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
