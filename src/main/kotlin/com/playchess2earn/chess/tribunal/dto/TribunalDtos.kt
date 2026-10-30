package com.playchess2earn.chess.tribunal.dto

import com.playchess2earn.chess.tribunal.CaseStatus
import com.playchess2earn.chess.tribunal.ModeratorBondState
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
    /**
     * The appellant's statement, on an appeal: the evidence they added. Only
     * for a reviewer on this case's panel; null for everyone else, on a
     * public endpoint (EG-572).
     */
    val statement: String? = null,
)

/** One reviewer's public entry in a resolved case's panel. */
data class TribunalPanelistDto(
    val nickname: String,
    val accuracyPct: Int?,
    val vote: VoteChoice,
    val rationale: String,
)

/**
 * One keyset page of the verdict archive (EG-657).
 *
 * There is no page number. [nextCursor] is an opaque token naming the last
 * case of this page: hand it back as `after` to get the next one, so a case
 * resolved while somebody is reading cannot shift the window under them
 * (EG-633). Null when there is nothing more to ask for.
 *
 * The server issues it rather than letting the client build one out of a row,
 * because two cases can be resolved in the same instant and only the id tells
 * them apart — a cursor on the time alone would serve one of them twice or
 * skip it.
 */
data class TribunalArchivePageDto(
    val items: List<TribunalResolvedCaseDto>,
    val hasMore: Boolean,
    val nextCursor: String?,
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
    /**
     * The round the case is about, as a game row a reader can open (EG-576);
     * null when the case names no game or round, or the round is not on
     * record.
     */
    val game: TribunalCaseGameDto? = null,
)

/**
 * The one round a case names, as the archive and the lockout screen show it:
 * who the accused played, at what time control and stake, and when (EG-576).
 *
 * [opponentNickname] is whoever sat across from the accused in that round —
 * every rematch swaps the colours. [timeBase] and [timeIncrement] are in the
 * units `GameHistoryDto` uses; [playedAt] is epoch millis.
 *
 * **No engine figure, ever.** This is public, and the detector's measurements
 * reach only the assigned panel, through the dossier — the same rule as
 * [TribunalResolvedCaseDto.evidence]. A test pins the field list.
 */
data class TribunalCaseGameDto(
    val gameId: String,
    val roundNumber: Int,
    val opponentNickname: String,
    val timeBase: Int,
    val timeIncrement: Int,
    val stake: BigDecimal,
    val playedAt: Long,
)

/** The current user's have/need standing against the moderator requirements. */
data class EligibilityDto(
    val reputationHave: Int,
    val reputationNeed: Int,
    val gamesHave: Int,
    val gamesNeed: Int,
    val accountAgeMonthsHave: Int,
    val accountAgeMonthsNeed: Int,
    val calibrationPassed: Boolean,
    val calibrationScore: Int?,
    val calibrationPassMark: Int,
    val calibrationQuestions: Int,
    val bondHeldUsd: BigDecimal,
    val bondRequiredUsd: BigDecimal,
    /**
     * The three earned axes alone.
     *
     * Shipped alongside [meetsAll] because the client's call to action is
     * enabled on the latter — which now also demands a calibration pass and a
     * posted bond, neither of which can be started without pressing it.
     */
    val meetsBaseline: Boolean,
    val meetsAll: Boolean,
)

/** The current user's moderator status + eligibility. */
data class TribunalModeratorStatusDto(
    val isModerator: Boolean,
    val accuracyPct: Int?,
    val reviewedCount: Int?,
    /**
     * What the fine pool paid this reviewer since the first of the month, UTC
     * (EG-667) — the figure the mockup prints beside the accuracy, and the one
     * the screen has promised candidates in writing all along.
     *
     * Null for anyone who is not a moderator, as [accuracyPct] and
     * [reviewedCount] are: their card has no earnings line, and a 0.00 on it
     * would read as a moderator who earned nothing.
     */
    val earningsThisMonthUsd: BigDecimal?,
    val eligibility: EligibilityDto,
    val bond: ModeratorBondDto,
    /** Null when the account has never sat the test. */
    val calibration: CalibrationStateDto?,
)

/**
 * The bond, as the moderator screen reads it.
 *
 * [requiredUsd] and [returnAccuracyPct] ride along so the published copy can
 * interpolate them rather than restate them — the two drifting apart is the
 * failure `TribunalProperties.votingWindow` records having already happened.
 */
data class ModeratorBondDto(
    val requiredUsd: BigDecimal,
    val heldUsd: BigDecimal,
    val state: ModeratorBondState?,
    val postedAt: Long?,
    val settledAt: Long?,
    val returnAccuracyPct: Int,
)

/** Where a candidate stands on the calibration test. Timestamps are epoch ms. */
data class CalibrationStateDto(
    val attempt: Int,
    val questionsAsked: Int,
    val passMark: Int,
    val score: Int?,
    val passed: Boolean,
    val submittedAt: Long?,
    /** When another attempt may be started; null when there is nothing to wait for. */
    val retakeAvailableAt: Long?,
    /** The sitting still open right now, if any. */
    val liveSessionId: Long?,
    val liveExpiresAt: Long?,
)

/**
 * One question: the public face of a decided case.
 *
 * Deliberately the same four fields the open-case list shows and no more — a
 * candidate who could read the verdict, the panel or the dossier is not being
 * tested.
 */
data class CalibrationQuestionDto(
    val position: Int,
    val caseId: Long,
    val type: TribunalCaseType,
    val title: String,
    val evidence: String?,
    val stake: BigDecimal?,
)

/** A sitting, handed out at start and again on resume. */
data class CalibrationSessionDto(
    val sessionId: Long,
    val expiresAt: Long,
    val passMark: Int,
    val questions: List<CalibrationQuestionDto>,
)

/** One answer in the submitted paper. */
data class CalibrationAnswerRequest(
    val position: Int,
    val choice: VoteChoice,
)

/**
 * POST body for submitting a sitting.
 *
 * Bounded because everything past the paper's own length is discarded anyway,
 * and a body of a hundred thousand answers would be deserialised in full before
 * that became apparent.
 */
data class SubmitCalibrationRequest(
    @field:Size(max = MAX_CALIBRATION_ANSWERS, message = "Too many answers")
    val answers: List<CalibrationAnswerRequest>,
)

/** Comfortably above any paper this ships with; a ceiling, not a target. */
const val MAX_CALIBRATION_ANSWERS = 50

/** How a sitting came out. */
data class CalibrationResultDto(
    val sessionId: Long,
    val score: Int,
    val questionsAsked: Int,
    val passMark: Int,
    val passed: Boolean,
    val retakeAvailableAt: Long?,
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
    /**
     * The appellant's statement as filed, read back to them from the server
     * (EG-577); null until an appeal is filed. This endpoint answers only the
     * accused, so it is theirs to read.
     */
    val statement: String? = null,
    /**
     * What the verdict clawed back off the accused for the victim's refund, off
     * the case's refund row; null when it refunded nobody (EG-577).
     */
    val clawedBackAmount: BigDecimal? = null,
    /** Epoch millis an overturn gave [clawedBackAmount] back (EG-571); null until it has. */
    val clawbackReturnedAt: Long? = null,
)

/** POST body for filing an appeal. Text only — there are no attachments. */
data class AppealRequest(
    @field:NotBlank
    @field:Size(min = 1, max = 4000)
    val statement: String,
)
