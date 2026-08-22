package com.playchess2earn.chess.tribunal.dto

import com.playchess2earn.chess.tribunal.CaseStatus
import com.playchess2earn.chess.tribunal.TribunalCaseType
import com.playchess2earn.chess.tribunal.Verdict
import com.playchess2earn.chess.tribunal.VoteChoice
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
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
    /**
     * Set when this case is an APPEAL of another. The panel needs to know it is
     * re-hearing a decided case rather than opening a fresh one — the question in
     * front of them is different, and so is the bar.
     */
    val appealOfCaseId: Long? = null,
    /** The appellant's statement, on an appeal. It is the evidence they added. */
    val statement: String? = null,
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
    /** Set when this resolved case is an appeal of another. */
    val appealOfCaseId: Long? = null,
    /**
     * When an appeal overturned this case, and which case did it. Both null on
     * the overwhelming majority of rows.
     *
     * The archive is the public record, and a verdict that was later found wrong
     * has to say so in the same place it was published. Hiding the correction
     * where only the appellant can see it would leave the original standing for
     * everybody else.
     */
    val overturnedAt: Long? = null,
    val overturnedByCaseId: Long? = null,
    /**
     * Decided because the clock ran out rather than because the panel finished.
     *
     * Published, not hidden. [total] is the number of reviewers who actually
     * sealed a vote, so a timed-out case can honestly show "2 of 2" — and without
     * this flag beside it, a reader has no way to tell that from a panel of two.
     */
    val timedOut: Boolean = false,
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

/**
 * Why an appeal cannot be filed on a case right now.
 *
 * A DTO enum and nothing else — never `@Enumerated` on an entity, so it carries
 * no CHECK constraint and adding a reason later needs no migration. The client
 * renders its own copy from the key rather than displaying a server sentence.
 */
enum class AppealBlockReason {
    /** The viewer is not the person the case is about. */
    NOT_THE_ACCUSED,

    /** The case has not been decided yet — there is nothing to appeal. */
    NOT_RESOLVED,

    /** The case was dismissed. Winning it once is not something to appeal. */
    NOT_GUILTY_VERDICT,

    /** Past the appeal window. */
    WINDOW_CLOSED,

    /** This case has already had its one appeal. */
    ALREADY_APPEALED,

    /** The case is itself an appeal. Appeals are not appealable. */
    IS_AN_APPEAL,
}

/**
 * Everything the lockout and appeal screens need about one case's appeal: whether
 * one can be filed, and how the filed one is going.
 *
 * Read on `GET /tribunal/cases/{caseId}/appeal` rather than folded into the
 * account-lock payload on `/user/@me`. The lock is built in `user` out of a
 * `reputation` snapshot, and teaching `reputation` about appeals would point an
 * edge at `tribunal` where one already points the other way. It also has to
 * survive the lock being lifted: somebody who WON their appeal has no lock left,
 * and still has to be able to read the decision.
 */
data class AppealStateDto(
    val originalCaseId: Long,
    val canAppeal: Boolean,
    val blockedBy: AppealBlockReason?,
    /** Epoch millis; null when the case was never appealable to begin with. */
    val appealDeadline: Long?,
    val minStatementChars: Int,
    val appealCaseId: Long?,
    val appealStatus: CaseStatus?,
    val appealFiledAt: Long?,
    /** Blind while the appeal is open: how many of the new panel have sealed, and how many there are. */
    val appealVotesIn: Int?,
    val appealVotesNeeded: Int?,
    val appealClosesAt: Long?,
    /** NOT_GUILTY means overturned; GUILTY means the original verdict stands. */
    val appealOutcome: Verdict?,
    val overturnedAt: Long?,
)

/** POST body for filing an appeal. Text only — there are no attachments. */
data class AppealRequest(
    @field:NotBlank
    @field:Size(min = 1, max = 4000)
    val statement: String,
)
