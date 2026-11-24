package com.playchess2earn.chess.puzzle.dto

import com.playchess2earn.chess.puzzle.PuzzleAttemptResult
import com.playchess2earn.chess.puzzle.PuzzleMode
import com.playchess2earn.chess.puzzle.PuzzlePayoutStatus
import com.playchess2earn.chess.puzzle.PuzzlePlayerOutcome
import com.playchess2earn.chess.puzzle.PuzzleSessionStatus
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import java.math.BigDecimal

/**
 * One puzzle as the solver sees it.
 *
 * Deliberately does NOT carry the solution, the Lichess id or the source game
 * URL. The solution is read only inside `PuzzleValidator`; the id and URL would
 * let a client look the position up. [theme] is null during a paid attempt for
 * the same reason — "Back rank" tells you what to play.
 *
 * [servedAt] is the server's stamp and the only basis for timing.
 */
data class PuzzleServeDto(
    val ordinal: Int,
    val fen: String,
    val sideToMove: String,
    val rating: Int,
    /** How many moves the solver has to find (replies excluded). */
    val moveCount: Int,
    val ply: Int,
    val theme: String?,
    val servedAt: Long,
)

/** One mode's terms, and whether it can be entered right now. */
data class PuzzleModeDto(
    val key: PuzzleMode,
    val seats: Int,
    val stakes: List<BigDecimal>,
    val rakeBps: Int,
    val durationSecs: Int?,
    val targetSolves: Int?,
    val multiplierBps: Int?,
    /**
     * Whether the mode is offered. Availability is the server's call — a paid
     * mode needs both the module switch and `money.enforce`, and the client must
     * never decide this for itself.
     */
    val available: Boolean,
    /**
     * Whether the mode is one of the busiest this week, by seated players.
     * Measured on the server, never configured — a "popular" badge is a claim
     * about other people's activity. Defaults false so an older client reading
     * a newer payload, or the reverse, sees no badge rather than an error.
     */
    val popular: Boolean = false,
    /**
     * How a ranked field's pot is split, in basis points per paid place, best
     * rank first — the terms settlement pays by. Null for a mode that does not
     * rank a field (free, rush, duel).
     */
    val splitBps: List<Int>? = null,
)

/** A participant's live scoreboard within a session. */
data class PuzzlePlayerDto(
    val nickname: String,
    val avatarUrl: String?,
    val score: Int,
    val solved: Int,
    val misses: Int,
    val combo: Int,
    val place: Int?,
    val outcome: PuzzlePlayerOutcome,
    val payout: BigDecimal,
    val isYou: Boolean,
    /**
     * The player's puzzle rating, as the open-seat card shows it. Nullable so
     * a client reading an older payload, or a server that cannot say, shows no
     * number rather than a wrong one.
     */
    val rating: Int? = null,
    /** The verified title only; a chess-rating tier would contradict [rating]. */
    val title: String? = null,
    /**
     * Whether this player's run is over while the session may still be on —
     * a tournament player who finished early (EG-778) has a frozen score and
     * no more moves. Every player reads true once the session has closed.
     * Nullable so an older client, and an older server, simply have no flag.
     */
    val finished: Boolean? = null,
    /**
     * Where [payout]'s winnings stand in the fair-play review (EG-824): NONE
     * for a loss, a refund or the free mode; UNDER_REVIEW until the automatic
     * check or an admin decides; then CREDITED or REFUSED. [payout] is the
     * whole amount the seat won, its returned stake included.
     */
    val payoutStatus: PuzzlePayoutStatus = PuzzlePayoutStatus.NONE,
)

/**
 * The whole state of a session for the caller. Doubles as the reconnect
 * snapshot, so it carries the clock as an absolute [deadlineAt] plus the
 * server's [serverNow] — the client interpolates between them instead of
 * running its own authoritative timer.
 */
data class PuzzleSessionDto(
    val id: String,
    val mode: PuzzleMode,
    val status: PuzzleSessionStatus,
    val stake: BigDecimal,
    val pot: BigDecimal,
    val seats: Int,
    val targetSolves: Int?,
    val maxMisses: Int?,
    val deadlineAt: Long?,
    /**
     * When play actually begins. A matched session is created a few seconds
     * ahead so both clients can run the same countdown; a move before this is
     * refused.
     */
    val startsAt: Long?,
    val serverNow: Long,
    val players: List<PuzzlePlayerDto>,
    /** The puzzle to solve now; null once the session is over. */
    val current: PuzzleServeDto?,
    val ratingDelta: Int?,
    /** As [PuzzleModeDto.splitBps]: the shares this session's podium is paid. */
    val splitBps: List<Int>? = null,
)

/** Request body for starting a staked session. */
data class PuzzleSessionCreateDto(
    val mode: PuzzleMode,
    @field:DecimalMin("0.0")
    val stake: BigDecimal,
    /**
     * The open table this request is for, from the card the player tapped.
     *
     * Absent on a plain Play, which asks only for the best pairing at the
     * stake. Present, it is binding rather than a hint: a table that has gone
     * is refused, never swapped for another one.
     */
    val tableId: String? = null,
)

/**
 * A submitted solver move.
 *
 * [ply] is asserted against the server's own attempt row, which is what makes a
 * replayed or duplicated request a no-op. [clientElapsedMs] is accepted as
 * telemetry only — it is logged when it diverges from the server's own delta and
 * never used to score.
 *
 * [telemetry] is optional (EG-821): an old client sends none and keeps working.
 */
data class PuzzleMoveDto(
    @field:Min(0)
    val ordinal: Int,
    @field:Min(0)
    val ply: Int,
    @field:NotBlank
    @field:Size(min = 4, max = 5)
    val uci: String,
    val clientElapsedMs: Long? = null,
    @field:Valid
    val telemetry: PuzzleMoveTelemetryDto? = null,
)

/**
 * What the solve screen saw since this position (ply) was served (EG-821).
 *
 * Fair-play evidence only, kept on the attempt and read by the puzzle risk
 * score next to the server's own timing — never scored on its own, because
 * every field is the client's word. No keystrokes, no screen content, no
 * process list: counts and flags, nothing a player typed or looked at.
 */
data class PuzzleMoveTelemetryDto(
    /** Window blur / app-to-background transitions. */
    @field:Min(0)
    @field:Max(MAX_BLURS)
    val blurCount: Int,
    /** Time the page or app was hidden, in milliseconds. */
    @field:Min(0)
    @field:Max(MAX_HIDDEN_MS)
    val hiddenMs: Long,
    /** Pointer events over the board. */
    @field:Min(0)
    @field:Max(MAX_POINTER_EVENTS)
    val pointerEvents: Int,
    /** Whether the pointer hovered the board before the move was made. */
    val hoveredBeforeMove: Boolean,
    @field:Pattern(regexp = "drag|tap|keyboard|unknown")
    val inputKind: String,
    /** `navigator.webdriver`, false off the web. */
    val webdriver: Boolean,
    @field:Pattern(regexp = "web|android|ios|macos|windows|linux")
    val platform: String,
) {
    companion object {
        const val MAX_BLURS = 10_000L
        const val MAX_HIDDEN_MS = 86_400_000L
        const val MAX_POINTER_EVENTS = 100_000L
    }
}

/** The server's verdict on a submitted move, plus the state it produced. */
data class PuzzleMoveResultDto(
    val correct: Boolean,
    /** The opponent's scripted answer, already applied to [fen]. */
    val replyUci: String?,
    /** The authoritative position after the move and the reply. */
    val fen: String?,
    val solved: Boolean,
    val result: PuzzleAttemptResult,
    val points: Int,
    val score: Int,
    val solvedCount: Int,
    val misses: Int,
    val combo: Int,
    /** Revealed only once the puzzle is over, never while it is being solved. */
    val theme: String?,
    val next: PuzzleServeDto?,
    /** Populated only when this move ended the session. */
    val session: PuzzleSessionDto?,
)

/** A hint is the from-square and nothing else — never the destination. */
data class PuzzleHintDto(
    @field:Min(0)
    val ordinal: Int,
)

data class PuzzleHintResultDto(
    val fromSquare: String,
    /** Share of the points a hinted solve still earns, in basis points. */
    val pointsFactorBps: Int,
)

data class PuzzleStatsDto(
    val rating: Int,
    val solved: Int,
    val winRatePercent: Int,
    val dayStreak: Int,
    val bestStreak: Int,
    val netEarned: BigDecimal,
)

data class PuzzleLeaderboardRowDto(
    val rank: Int,
    val nickname: String,
    val avatarUrl: String?,
    val title: String?,
    val solved: Long,
    val earned: BigDecimal,
)

data class PuzzleLeaderboardDto(
    val top: List<PuzzleLeaderboardRowDto>,
    /** The caller's own row, even when they are outside the top — null if anonymous. */
    val you: PuzzleLeaderboardRowDto?,
)

/**
 * The shared scoreboard pushed over STOMP.
 *
 * Carries no fen and no solution on purpose: a duel opponent subscribes to the
 * same topic, and handing them the position would hand them the puzzle they are
 * racing to solve. The position only ever travels over the solver's own REST
 * response.
 */
data class PuzzleSessionStompDto(
    val id: String,
    val mode: PuzzleMode,
    val status: PuzzleSessionStatus,
    val seats: Int,
    val seatsTaken: Int,
    val startsAt: Long?,
    val deadlineAt: Long?,
    val serverNow: Long,
    val players: List<Player>,
) {
    data class Player(
        val nickname: String,
        val avatarUrl: String?,
        val score: Int,
        val solved: Int,
        val misses: Int,
        val isDone: Boolean,
        /** As [PuzzlePlayerDto.rating]: the client folds this over the REST one. */
        val rating: Int? = null,
        /** As [PuzzlePlayerDto.title]. */
        val title: String? = null,
        /** As [PuzzlePlayerDto.finished]: the rest of the field sees a finish land. */
        val finished: Boolean? = null,
    )
}

/**
 * One easy puzzle for the marketing page, solution included.
 *
 * The only DTO that ever carries a solution, and deliberately its own endpoint
 * rather than a flag on the serve path — so "the solution never leaves the
 * server" holds without exception everywhere money is involved. Nothing here is
 * rated, scored or paid.
 */
data class PuzzleDemoDto(
    val fen: String,
    val sideToMove: String,
    val solutionUci: List<String>,
    val rating: Int,
    val theme: String?,
)

/**
 * The player waiting at an open table — the opener, whoever joined since.
 *
 * [rating] is the opener's own puzzle rating, not the queue's score: a partial
 * join re-scores the table with the joiner's rating, and a number next to a
 * name must be that person's. [title] is the verified one only, the way
 * tournaments show it: the number beside it is the *puzzle* rating, and a tier
 * inferred from the chess rating next to a puzzle number would lie about one or
 * the other.
 */
data class PuzzleOpenSeatPlayerDto(
    val nickname: String,
    val avatarUrl: String?,
    val title: String?,
    val rating: Int,
)

/**
 * One open table in the live-now strip — a table the viewer can actually join:
 * inside their rating band, not their own, still matching.
 */
data class PuzzleOpenSeatDto(
    val tableId: String,
    val mode: PuzzleMode,
    val stake: BigDecimal,
    val pot: BigDecimal,
    val seats: Int,
    val seatsTaken: Int,
    /** Epoch ms the table opened; the ⏳ wait is measured against [PuzzleHubDto.serverNow]. */
    val openedAt: Long,
    /** The opener — the face on the card. */
    val player: PuzzleOpenSeatPlayerDto,
    /** Tables open at this mode × stake. Kept one release for bundles that still require it. */
    val openTables: Long,
)

/** Everything the hub screen needs, in one round trip. */
data class PuzzleHubDto(
    val rating: Int,
    val dayStreak: Int,
    val earned7d: BigDecimal,
    val isFreeAvailable: Boolean,
    val modes: List<PuzzleModeDto>,
    val stats: PuzzleStatsDto,
    val leaderboard: PuzzleLeaderboardDto,
    /** A session the user walked away from and can rejoin. */
    val resumableSessionId: String?,
    /** Tables waiting for a field right now. Empty until matched modes are on. */
    val openSeats: List<PuzzleOpenSeatDto> = emptyList(),
    /**
     * The server's clock when this was built, epoch ms. The client measures
     * every [PuzzleOpenSeatDto.openedAt] against it rather than its own clock,
     * the way a session's countdown is measured against `PuzzleSessionDto.serverNow`.
     */
    val serverNow: Long,
)

/** One paid-puzzle payout in the admin review queue (EG-824). */
data class PuzzlePayoutReviewDto(
    val id: Long,
    val sessionId: String,
    val mode: PuzzleMode?,
    val userId: Long,
    val nickname: String?,
    /** The winnings held, over the stake already returned. */
    val amount: BigDecimal,
    val status: PuzzlePayoutStatus,
    val riskScore: Int?,
    val reasons: List<String>,
    /** The admin who decided it; null for the automatic check or while waiting. */
    val decidedBy: Long?,
    val decidedAt: Long?,
    val refuseReason: String?,
    /** The Tribunal case a refusal opened. */
    val caseId: Long?,
    val createdAt: Long?,
)

/** An admin's refusal: the reason is kept with the decision, never published. */
data class PuzzlePayoutRefuseDto(
    @field:NotBlank
    @field:Size(max = 500)
    val reason: String,
)
