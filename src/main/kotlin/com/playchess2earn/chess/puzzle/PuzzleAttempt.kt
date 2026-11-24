package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.puzzle.dto.PuzzleMoveTelemetryDto
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant
import java.util.Date

/**
 * One puzzle served to one participant.
 *
 * [ply] is the index into the puzzle's solution that the solver is expected to
 * play next. A submit asserts both `result == PENDING` and the caller's ply
 * against this column, which is what makes a replayed or duplicated request find
 * an already-advanced attempt instead of scoring twice.
 *
 * [servedAt] is stamped by the server when the puzzle is handed out and is the
 * only basis for timing — a client-reported elapsed time is telemetry, never
 * score.
 *
 * [user] is denormalised off [player] so "has this user already solved this
 * puzzle" is a two-column index lookup rather than a join; that rule is what
 * stops rating being farmed by re-solving a known position.
 */
@Entity
@Table(
    name = "puzzle_attempts",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_puzzle_attempts_ordinal", columnNames = ["player_id", "ordinal"]),
    ],
)
class PuzzleAttempt(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "player_id", referencedColumnName = "id", nullable = false)
    val player: PuzzleSessionPlayer,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "puzzle_id", referencedColumnName = "id", nullable = false)
    val puzzle: Puzzle,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    /** Zero-based position of this puzzle within the participant's session. */
    @Column(nullable = false)
    val ordinal: Int,
    @Column(nullable = false)
    val ply: Int = 0,
    @Column(name = "wrong_moves", nullable = false)
    val wrongMoves: Int = 0,
    @Column(name = "hint_used", nullable = false)
    val hintUsed: Boolean = false,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val result: PuzzleAttemptResult = PuzzleAttemptResult.PENDING,
    @Column(nullable = false)
    val points: Int = 0,
    @Column(name = "served_at", nullable = false)
    val servedAt: Instant,
    @Column(name = "settled_at")
    val settledAt: Instant? = null,
    @Column(name = "elapsed_ms")
    val elapsedMs: Long? = null,
    /**
     * The frame this attempt was served in (EG-817). Fixed at serve time: the
     * validator, the hint and the reply all answer in it for the attempt's life.
     */
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val transform: PuzzleTransform = PuzzleTransform.IDENTITY,
    /**
     * Client telemetry (EG-821), summed over the solver moves that carried
     * any; every column is null while none did, which is an old client, not a
     * clean one. Evidence for the fair-play score, never scored on its own.
     */
    @Column(name = "telemetry_moves")
    val telemetryMoves: Int? = null,
    @Column(name = "telemetry_blur_count")
    val telemetryBlurCount: Int? = null,
    @Column(name = "telemetry_hidden_ms")
    val telemetryHiddenMs: Long? = null,
    @Column(name = "telemetry_pointer_events")
    val telemetryPointerEvents: Int? = null,
    /** Moves made without the pointer ever hovering the board first. */
    @Column(name = "telemetry_unhovered_moves")
    val telemetryUnhoveredMoves: Int? = null,
    /** The latest move's input kind: drag, tap, keyboard or unknown. */
    @Column(name = "telemetry_input_kind", length = 16)
    val telemetryInputKind: String? = null,
    /** Whether any move reported `navigator.webdriver`. */
    @Column(name = "telemetry_webdriver")
    val telemetryWebdriver: Boolean? = null,
    @Column(name = "telemetry_platform", length = 16)
    val telemetryPlatform: String? = null,
    /**
     * The widest gap seen between the client's stopwatch and the server's on
     * this attempt (EG-818); null while the client reported none.
     */
    @Column(name = "clock_drift_ms")
    val clockDriftMs: Long? = null,
) : AbstractEntity() {
    /** Whether the solve was clean — no wrong move and no hint. */
    val isClean: Boolean
        get() = result == PuzzleAttemptResult.SOLVED && wrongMoves == 0 && !hintUsed
}

fun PuzzleAttempt.copy(
    ply: Int = this.ply,
    wrongMoves: Int = this.wrongMoves,
    hintUsed: Boolean = this.hintUsed,
    result: PuzzleAttemptResult = this.result,
    points: Int = this.points,
    settledAt: Instant? = this.settledAt,
    elapsedMs: Long? = this.elapsedMs,
    transform: PuzzleTransform = this.transform,
    telemetryMoves: Int? = this.telemetryMoves,
    telemetryBlurCount: Int? = this.telemetryBlurCount,
    telemetryHiddenMs: Long? = this.telemetryHiddenMs,
    telemetryPointerEvents: Int? = this.telemetryPointerEvents,
    telemetryUnhoveredMoves: Int? = this.telemetryUnhoveredMoves,
    telemetryInputKind: String? = this.telemetryInputKind,
    telemetryWebdriver: Boolean? = this.telemetryWebdriver,
    telemetryPlatform: String? = this.telemetryPlatform,
    clockDriftMs: Long? = this.clockDriftMs,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): PuzzleAttempt =
    PuzzleAttempt(
        id = this.id,
        player = this.player,
        puzzle = this.puzzle,
        user = this.user,
        ordinal = this.ordinal,
        ply = ply,
        wrongMoves = wrongMoves,
        hintUsed = hintUsed,
        result = result,
        points = points,
        servedAt = this.servedAt,
        settledAt = settledAt,
        elapsedMs = elapsedMs,
        transform = transform,
        telemetryMoves = telemetryMoves,
        telemetryBlurCount = telemetryBlurCount,
        telemetryHiddenMs = telemetryHiddenMs,
        telemetryPointerEvents = telemetryPointerEvents,
        telemetryUnhoveredMoves = telemetryUnhoveredMoves,
        telemetryInputKind = telemetryInputKind,
        telemetryWebdriver = telemetryWebdriver,
        telemetryPlatform = telemetryPlatform,
        clockDriftMs = clockDriftMs,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }

/**
 * This attempt with one more move's telemetry summed in (EG-821). A move that
 * carried none leaves the attempt exactly as it was.
 */
fun PuzzleAttempt.observed(telemetry: PuzzleMoveTelemetryDto?): PuzzleAttempt {
    if (telemetry == null) return this

    return copy(
        telemetryMoves = (telemetryMoves ?: 0) + 1,
        telemetryBlurCount = (telemetryBlurCount ?: 0) + telemetry.blurCount,
        telemetryHiddenMs = (telemetryHiddenMs ?: 0L) + telemetry.hiddenMs,
        telemetryPointerEvents = (telemetryPointerEvents ?: 0) + telemetry.pointerEvents,
        telemetryUnhoveredMoves = (telemetryUnhoveredMoves ?: 0) + if (telemetry.hoveredBeforeMove) 0 else 1,
        telemetryInputKind = telemetry.inputKind,
        telemetryWebdriver = (telemetryWebdriver ?: false) || telemetry.webdriver,
        telemetryPlatform = telemetry.platform,
    )
}
