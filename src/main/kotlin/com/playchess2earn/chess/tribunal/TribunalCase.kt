package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import java.math.BigDecimal
import java.util.Date

/**
 * One community-moderation case. Originates from a complaint (report-a-game) or
 * auto-detection; references the game/complaint by scalar id (no FK). Resolves
 * once every assigned reviewer ([TribunalVote]) has sealed a vote: a 4-of-5
 * majority sets [verdict] + [status]=RESOLVED (GUILTY applies [type]'s reputation
 * penalty), a split escalates to staff.
 */
@Entity
@Table(
    name = "tribunal_cases",
    indexes = [
        Index(name = "idx_tribunal_cases_status", columnList = "status, closes_at"),
        Index(name = "idx_tribunal_cases_accused", columnList = "accused_nickname"),
    ],
)
class TribunalCase(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "game_id")
    val gameId: String? = null,
    /**
     * The round of [gameId] the case is about (EG-489): a series holds several
     * on one game id, and a verdict refunds — and takes out of the score — the
     * round its case names. Set at open from what pointed at it: the report's
     * round, the detector's newest flagged round, the collusion finding's.
     * Null on a case with no game, and on every case opened before cases named
     * their round, which keep the old rule: the latest round that settled.
     */
    @Column(name = "round_number")
    val roundNumber: Int? = null,
    @Column(name = "complaint_id")
    val complaintId: Long? = null,
    @Column
    @Enumerated(EnumType.STRING)
    val type: TribunalCaseType,
    @Column(name = "accused_nickname")
    val accusedNickname: String,
    @Column(name = "reporter_nickname")
    val reporterNickname: String? = null,
    // Prose, TEXT as its migration declared; the entity used to leave it at
    // varchar(255), which `ddl-auto: update` then imposed (EG-500).
    @Column(columnDefinition = "text")
    val evidence: String? = null,
    @Column
    val stake: BigDecimal? = null,
    @Column
    @Enumerated(EnumType.STRING)
    val status: CaseStatus,
    @Column
    @Enumerated(EnumType.STRING)
    val verdict: Verdict? = null,
    @Column(name = "penalty_summary", columnDefinition = "text")
    val penaltySummary: String? = null,
    @Column(name = "opened_at")
    val openedAt: Date? = null,
    @Column(name = "closes_at")
    val closesAt: Date? = null,
    @Column(name = "resolved_at")
    val resolvedAt: Date? = null,
    /**
     * The collusion finding this case came from, when it came from one.
     *
     * Win-trading involves two accounts, and this entity holds exactly one, so a
     * pair becomes two independent cases. This column is what ties them back
     * together for a reviewer.
     *
     * It does **not** make them decide together: `assignReviewers` draws a fresh
     * panel per case and they vote blind, so the two halves of one pair can come
     * back with different verdicts on identical evidence. That is a real
     * property of the design rather than an oversight — this column makes it
     * visible instead of hiding it.
     */
    @Column(name = "finding_id")
    val findingId: Long? = null,
    /**
     * The case this one appeals, when this row IS an appeal.
     *
     * An appeal is not a table of its own: it is the same object — an accusation
     * put to five reviewers who vote blind and need [TribunalProperties.verdictThreshold]
     * to carry it — so it reuses this entity, its panel, its sealing rules and
     * its public archive. On an appeal row [verdict] reads inverted from the
     * appellant's point of view: NOT_GUILTY means the original was overturned,
     * GUILTY means it stands.
     *
     * Null on ordinary cases, which is every case but one per appeal.
     */
    @Column(name = "appeal_of_case_id")
    val appealOfCaseId: Long? = null,
    /** The appellant's own account, on an appeal row. Text only — there are no attachments. */
    @Column(name = "statement", columnDefinition = "TEXT")
    val statement: String? = null,
    /**
     * Stamped on the ORIGINAL row when its appeal carries.
     *
     * Denormalised rather than derived: the public archive renders every resolved
     * case in one loop, and asking "is there an appeal row pointing here that
     * won" per case would put a query inside it.
     */
    @Column(name = "overturned_at")
    val overturnedAt: Date? = null,
    @Column(name = "overturned_by_case_id")
    val overturnedByCaseId: Long? = null,
    /**
     * Decided because the clock ran out, not because the panel finished.
     *
     * Read by three things that would otherwise be wrong: the public archive
     * (which must not present a two-person verdict as a full hearing), the
     * auto-detector's reopen cooldown (a cheat must not buy 30 days' immunity by
     * the panel not showing up) and reviewer accuracy (nobody should be marked
     * wrong against a verdict no panel reached).
     */
    @Column(name = "timed_out", nullable = false)
    val timedOut: Boolean = false,
) : AbstractEntity()

fun TribunalCase.copy(
    status: CaseStatus = this.status,
    verdict: Verdict? = this.verdict,
    penaltySummary: String? = this.penaltySummary,
    resolvedAt: Date? = this.resolvedAt,
    overturnedAt: Date? = this.overturnedAt,
    overturnedByCaseId: Long? = this.overturnedByCaseId,
    timedOut: Boolean = this.timedOut,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): TribunalCase =
    TribunalCase(
        id = this.id,
        gameId = this.gameId,
        roundNumber = this.roundNumber,
        complaintId = this.complaintId,
        type = this.type,
        accusedNickname = this.accusedNickname,
        reporterNickname = this.reporterNickname,
        evidence = this.evidence,
        stake = this.stake,
        status = status,
        verdict = verdict,
        penaltySummary = penaltySummary,
        openedAt = this.openedAt,
        closesAt = this.closesAt,
        resolvedAt = resolvedAt,
        findingId = this.findingId,
        // Write-once at open: an appeal never changes which case it appeals, and
        // a statement is never edited after it is filed.
        appealOfCaseId = this.appealOfCaseId,
        statement = this.statement,
        // Mutated after open, so these are parameters. A column added to the
        // entity but missed HERE is silently reset by every existing copy(...)
        // call — which is most of the write path.
        overturnedAt = overturnedAt,
        overturnedByCaseId = overturnedByCaseId,
        timedOut = timedOut,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
